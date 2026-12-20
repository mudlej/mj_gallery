package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import arrow.core.left
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.library.EditCommit
import com.mudlej.mjgallery.library.EditCommitFailure
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.library.EditCommitPhase
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.EditWarning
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
class EditorCommitTest {
    private val dispatcher = StandardTestDispatcher()
    private val engine = FakeEngine()
    private val coordinator = FakeCoordinator()
    private val models = Models()
    private val item = tile()
    private val id = operation()
    private val result = tile(99).key

    @BeforeEach fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    private fun idle() = dispatcher.scheduler.advanceUntilIdle()

    private fun edited(saved: SavedStateHandle = SavedStateHandle()) = models.editor(engine, coordinator, saved).apply {
        open(item)
        setViewport(800, 600)
        idle()
        rotateRight()
    }

    private fun commit(mode: EditCommitMode, phase: EditCommitPhase, failure: EditCommitFailure? = null, kept: Boolean = true) =
        EditCommit(id, mode, phase, item.key, item.displayName, result.takeIf { phase == EditCommitPhase.DONE }, failure, kept)

    @Test fun `nothing is saved until a choice is made, and Save needs a change`() {
        val model = models.editor(engine, coordinator).apply { open(item); setViewport(800, 600) }
        idle()
        model.requestSave()
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        model.rotateRight()
        model.requestSave()
        assertEquals(EditorCommitStage.Choosing, model.state.value.commit)
        model.dismissCommit()
        idle()
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        assertTrue(engine.exports.isEmpty() && coordinator.requests.isEmpty() && coordinator.consents.isEmpty())
    }

    @Test fun `save as copy exports the current recipe, commits it and closes with the new item`() {
        val model = edited()
        model.requestSave()
        model.chooseCopy()
        idle()
        assertEquals(listOf(EditOrientation(1)), engine.exports.map { it.orientation })
        val request = coordinator.requests.single()
        assertEquals(EditCommitMode.SAVE_COPY, request.mode)
        assertEquals(staged().file, request.staged)
        assertEquals(staged().sha256, request.sha256)
        assertEquals(EditorCommitStage.Committing(EditCommitMode.SAVE_COPY, id), model.state.value.commit)
        assertTrue(model.state.value.busy)
        coordinator.progress(id).value = commit(EditCommitMode.SAVE_COPY, EditCommitPhase.WRITING)
        idle()
        assertNull(model.state.value.exit)
        coordinator.progress(id).value = commit(EditCommitMode.SAVE_COPY, EditCommitPhase.DONE)
        idle()
        assertEquals(listOf(id), coordinator.acknowledged)
        assertEquals(EditorExit(EditorResult(EditCommitMode.SAVE_COPY, result)), model.state.value.exit)
        assertTrue(engine.discarded.isEmpty())
        assertTrue(coordinator.consents.isEmpty())
    }

    @Test fun `replace asks Android first, launches the request once and commits after approval`() {
        val model = edited()
        model.requestSave()
        model.chooseReplace()
        assertEquals(EditorCommitStage.RequestingConsent, model.state.value.commit)
        idle()
        assertEquals(listOf(item.key), coordinator.consents)
        assertTrue(engine.exports.isEmpty())
        assertSame(SENDER, model.takeConsent())
        assertNull(model.takeConsent())
        model.consentResult(true)
        idle()
        assertEquals(EditCommitMode.REPLACE, coordinator.requests.single().mode)
        coordinator.progress(id).value = commit(EditCommitMode.REPLACE, EditCommitPhase.DONE)
        idle()
        assertEquals(EditorExit(EditorResult(EditCommitMode.REPLACE, result)), model.state.value.exit)
    }

    @Test fun `a denied or unlaunchable consent leaves everything unchanged and exports nothing`() {
        val model = edited()
        val recipe = model.state.value.recipe
        model.requestSave()
        model.chooseReplace()
        idle()
        model.takeConsent()
        model.consentResult(false)
        idle()
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        assertEquals(EditorMessage.CONSENT_DENIED, model.state.value.message)
        assertEquals(recipe, model.state.value.recipe)
        model.messageShown()
        model.requestSave()
        model.chooseReplace()
        idle()
        model.takeConsent()
        model.consentLaunchFailed()
        assertEquals(EditorMessage.CONSENT_UNAVAILABLE, model.state.value.message)
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        assertTrue(engine.exports.isEmpty() && coordinator.requests.isEmpty())
    }

    @Test fun `another output format replaces by conversion, a locked folder offers no Replace, a consent failure is reported`() {
        engine.source = source(sameFormat = false)
        val model = edited()
        model.requestSave()
        assertEquals(ReplaceOffer.Available(EditCommitMode.CONVERT), model.state.value.replace)
        model.chooseReplace()
        idle()
        assertTrue(coordinator.consents.isEmpty())
        assertEquals(EditCommitMode.CONVERT, coordinator.requests.single().mode)
        coordinator.offer = EditCommitFailure.FOLDER_LOCKED.left()
        val locked = edited()
        locked.requestSave()
        locked.chooseReplace()
        idle()
        assertEquals(EditorCommitStage.Choosing, locked.state.value.commit)
        assertEquals(ReplaceOffer.Unavailable(EditCommitFailure.FOLDER_LOCKED), locked.state.value.replace)
        assertEquals(1, coordinator.requests.size)
        coordinator.offer = null
        engine.source = source()
        val other = edited()
        coordinator.consent = EditCommitFailure.SOURCE_UNAVAILABLE.left()
        other.requestSave()
        other.chooseReplace()
        idle()
        assertEquals(EditorCommitStage.Failed(EditCommitMode.REPLACE, EditorFailure.Commit(EditCommitFailure.SOURCE_UNAVAILABLE)),
            other.state.value.commit)
    }

    @Test fun `an export failure is typed with its numbers and never commits`() {
        engine.exportResult = EditError(EditFailure.NO_MEMORY, 4_000_000, 1_000_000).left()
        val model = edited()
        model.requestSave()
        model.chooseCopy()
        idle()
        assertEquals(EditorCommitStage.Failed(EditCommitMode.SAVE_COPY,
            EditorFailure.Export(EditFailure.NO_MEMORY, 4_000_000, 1_000_000)), model.state.value.commit)
        assertTrue(coordinator.requests.isEmpty() && engine.discarded.isEmpty())
        model.dismissCommit()
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        assertNull(model.state.value.exit)
    }

    @Test fun `a refused commit discards the staged file`() {
        coordinator.commitResult = EditCommitFailure.BUSY.left()
        val model = edited()
        model.requestSave()
        model.chooseCopy()
        idle()
        assertEquals(EditorCommitStage.Failed(EditCommitMode.SAVE_COPY, EditorFailure.Commit(EditCommitFailure.BUSY)),
            model.state.value.commit)
        assertEquals(listOf(staged()), engine.discarded)
    }

    @Test fun `a failed replacement says whether the original was kept`() {
        val model = edited()
        model.requestSave(); model.chooseReplace(); idle(); model.takeConsent(); model.consentResult(true); idle()
        coordinator.progress(id).value = commit(EditCommitMode.REPLACE, EditCommitPhase.FAILED, EditCommitFailure.VERIFY_FAILED)
        idle()
        assertEquals(EditorCommitStage.Failed(EditCommitMode.REPLACE, EditorFailure.Commit(EditCommitFailure.VERIFY_FAILED), true),
            model.state.value.commit)
        assertEquals(listOf(id), coordinator.acknowledged)
        assertTrue(engine.discarded.isEmpty())
        model.dismissCommit()
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        assertNull(model.state.value.exit)
    }

    @Test fun `an original left needing restore is reported, not acknowledged, and closes the editor`() {
        val model = edited()
        model.requestSave(); model.chooseReplace(); idle(); model.takeConsent(); model.consentResult(true); idle()
        coordinator.progress(id).value = commit(EditCommitMode.REPLACE, EditCommitPhase.NEEDS_RESTORE, EditCommitFailure.INTERRUPTED,
            kept = false)
        idle()
        assertEquals(EditorCommitStage.Failed(EditCommitMode.REPLACE, EditorFailure.Commit(EditCommitFailure.INTERRUPTED), false),
            model.state.value.commit)
        assertTrue(coordinator.acknowledged.isEmpty())
        model.dismissCommit()
        assertEquals(EditorExit(null), model.state.value.exit)
    }

    @Test fun `photo export progress reaches the save surface and stays a percentage`() {
        engine.exportGate = CompletableDeferred()
        engine.progressBeforeGate = listOf(null, 37)
        val model = edited()
        model.requestSave()
        model.chooseCopy()
        idle()
        assertEquals(EditorCommitStage.Exporting(EditCommitMode.SAVE_COPY, 37), model.state.value.commit)
        model.cancelExport()
        idle()
        engine.exportGate = CompletableDeferred()
        engine.progressBeforeGate = listOf(140)
        model.requestSave()
        model.chooseCopy()
        idle()
        assertEquals(EditorCommitStage.Exporting(EditCommitMode.SAVE_COPY, 100), model.state.value.commit)
    }

    @Test fun `cancelling during export stops it, and a file staged anyway is discarded`() {
        engine.exportGate = CompletableDeferred()
        val model = edited()
        model.requestSave()
        model.chooseCopy()
        idle()
        assertEquals(EditorCommitStage.Exporting(EditCommitMode.SAVE_COPY), model.state.value.commit)
        model.cancelExport()
        idle()
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        assertTrue(coordinator.requests.isEmpty() && engine.discarded.isEmpty())

        val gate = CompletableDeferred<Unit>()
        engine.exportGate = gate
        engine.exportIgnoresCancel = true
        model.requestSave()
        model.chooseCopy()
        idle()
        model.cancelExport()
        gate.complete(Unit)
        idle()
        assertEquals(listOf(staged()), engine.discarded)
        assertTrue(coordinator.requests.isEmpty())
        assertEquals(EditorCommitStage.None, model.state.value.commit)
    }

    @Test fun `once committed the save cannot be cancelled and Back waits`() {
        val model = edited()
        model.requestSave(); model.chooseCopy(); idle()
        model.cancelExport()
        model.back()
        model.requestClose()
        assertEquals(EditorCommitStage.Committing(EditCommitMode.SAVE_COPY, id), model.state.value.commit)
        assertNull(model.state.value.exit)
    }

    @Test fun `a commit in progress resumes observing after process death`() {
        val saved = SavedStateHandle()
        val first = edited(saved)
        first.requestSave(); first.chooseCopy(); idle()
        val restored = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        val second = models.editor(engine, coordinator, restored)
        assertEquals(EditorCommitStage.Committing(EditCommitMode.SAVE_COPY, id), second.state.value.commit)
        coordinator.progress(id).value = commit(EditCommitMode.SAVE_COPY, EditCommitPhase.DONE)
        idle()
        assertEquals(EditorExit(EditorResult(EditCommitMode.SAVE_COPY, result)), second.state.value.exit)
        assertNull(restored.get<String>("editor.commit.id"))
    }

    @Test fun `a commit the coordinator no longer knows is reported as lost`() {
        val model = edited()
        model.requestSave(); model.chooseCopy(); idle()
        coordinator.progress(id).value = commit(EditCommitMode.SAVE_COPY, EditCommitPhase.WRITING)
        idle()
        coordinator.progress(id).value = null
        idle()
        assertEquals(EditorCommitStage.Failed(EditCommitMode.SAVE_COPY, EditorFailure.Lost), model.state.value.commit)
    }

    @Test fun `an export cancelled outside the editor returns to editing with a message and commits nothing`() {
        engine.exportCancelledOutside = true
        val model = edited()
        model.requestSave()
        model.chooseCopy()
        idle()
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        assertEquals(EditorMessage.EXPORT_CANCELLED, model.state.value.message)
        assertTrue(coordinator.requests.isEmpty() && engine.discarded.isEmpty())
        assertNull(model.state.value.exit)
        engine.exportCancelledOutside = false
        model.messageShown()
        model.requestSave()
        model.chooseCopy()
        idle()
        assertEquals(EditorCommitStage.Committing(EditCommitMode.SAVE_COPY, id), model.state.value.commit)
    }

    @Test fun `while the staged file is handed over the save shows Saving and cannot be cancelled`() {
        val gate = CompletableDeferred<Unit>()
        coordinator.commitGate = gate
        val model = edited()
        model.requestSave(); model.chooseCopy(); idle()
        assertEquals(EditorCommitStage.Saving(EditCommitMode.SAVE_COPY), model.state.value.commit)
        assertTrue(model.state.value.busy)
        model.cancelExport()
        model.back()
        assertEquals(EditorCommitStage.Saving(EditCommitMode.SAVE_COPY), model.state.value.commit)
        gate.complete(Unit)
        idle()
        assertEquals(EditorCommitStage.Committing(EditCommitMode.SAVE_COPY, id), model.state.value.commit)
        assertTrue(engine.discarded.isEmpty())
    }

    @Test fun `a consent result that arrives after the process was recreated is accepted once`() {
        val saved = SavedStateHandle()
        val first = edited(saved)
        first.requestSave(); first.chooseReplace(); idle()
        assertSame(SENDER, first.takeConsent())
        val restored = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        val second = models.editor(engine, coordinator, restored).apply { open(item); setViewport(800, 600) }
        idle()
        assertEquals(EditorCommitStage.ConsentPending, second.state.value.commit)
        second.consentResult(true)
        second.consentResult(true)
        idle()
        assertEquals(EditCommitMode.REPLACE, coordinator.requests.single().mode)
        assertNull(restored.get<Boolean>("editor.commit.consent"))
        val third = models.editor(engine, coordinator, SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        third.back()
        assertEquals(EditorCommitStage.None, third.state.value.commit)
        third.consentResult(true)
        idle()
        assertEquals(1, coordinator.requests.size)
    }

    @Test fun `a restored consent approved before the photo session opens waits and then replaces`() {
        val saved = SavedStateHandle()
        val first = edited(saved)
        first.requestSave(); first.chooseReplace(); idle()
        assertSame(SENDER, first.takeConsent())
        val restored = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        val second = models.editor(engine, coordinator, restored)
        assertEquals(EditorCommitStage.ConsentPending, second.state.value.commit)
        second.consentResult(true)
        assertEquals(EditorCommitStage.Exporting(EditCommitMode.REPLACE), second.state.value.commit)
        idle()
        assertTrue(coordinator.requests.isEmpty())
        second.open(item)
        second.setViewport(800, 600)
        idle()
        assertEquals(EditCommitMode.REPLACE, coordinator.requests.single().mode)
        assertEquals(EditOrientation(1), engine.exports.single().orientation)
    }

    @Test fun `Remove metadata hides the location warning and Replace still asks for location access`() {
        val warnings = setOf(EditWarning.LOCATION_NOT_READABLE, EditWarning.FORMAT_CONVERSION)
        val keeping = SaveFacts(warnings, ReplaceOffer.Available(EditCommitMode.REPLACE), video = true)
        assertEquals(warnings, keeping.visibleWarnings)
        val removing = SaveFacts(warnings, ReplaceOffer.Available(EditCommitMode.REPLACE), video = true,
            metadata = EditMetadataPolicy.REMOVE)
        assertEquals(setOf(EditWarning.FORMAT_CONVERSION), removing.visibleWarnings)
        val copy = SaveFacts(warnings, ReplaceOffer.CopyOnly, video = false, metadata = EditMetadataPolicy.REMOVE)
        assertEquals(setOf(EditWarning.FORMAT_CONVERSION), copy.visibleWarnings)
        val model = edited()
        model.requestSave()
        model.setMetadata(EditMetadataPolicy.REMOVE)
        model.chooseReplace(locationGranted = false)
        assertEquals(ReplaceLocation.REQUESTED, model.state.value.replaceLocation)
        assertTrue(model.takeLocationRequest())
        model.locationResult(true)
        idle()
        assertEquals(listOf(item.key), coordinator.consents)
    }

    @Test fun `Replace without location access asks for it first and continues once it is granted`() {
        val model = edited()
        model.requestSave()
        model.chooseReplace(locationGranted = false)
        assertEquals(EditorCommitStage.Choosing, model.state.value.commit)
        assertEquals(ReplaceLocation.REQUESTED, model.state.value.replaceLocation)
        assertTrue(model.takeLocationRequest())
        assertFalse(model.takeLocationRequest())
        idle()
        assertTrue(coordinator.consents.isEmpty())
        model.locationResult(true)
        assertEquals(EditorCommitStage.RequestingConsent, model.state.value.commit)
        idle()
        assertEquals(listOf(item.key), coordinator.consents)
        assertEquals(ReplaceLocation.NONE, model.state.value.replaceLocation)
    }

    @Test fun `a refused location access keeps the sheet open with Save as copy still available`() {
        val model = edited()
        model.requestSave()
        model.locationResult(false)
        assertEquals(ReplaceLocation.NONE, model.state.value.replaceLocation)
        model.chooseReplace(locationGranted = false)
        model.takeLocationRequest()
        model.locationResult(false)
        idle()
        assertEquals(EditorCommitStage.Choosing, model.state.value.commit)
        assertEquals(ReplaceLocation.DENIED, model.state.value.replaceLocation)
        assertTrue(coordinator.consents.isEmpty() && engine.exports.isEmpty())
        model.chooseCopy()
        idle()
        assertEquals(EditCommitMode.SAVE_COPY, coordinator.requests.single().mode)
        model.dismissCommit()
        assertEquals(ReplaceLocation.NONE, model.state.value.replaceLocation)
    }
}
