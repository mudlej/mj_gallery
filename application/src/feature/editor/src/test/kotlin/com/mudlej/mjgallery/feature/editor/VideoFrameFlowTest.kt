package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import arrow.core.left
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.EditCommit
import com.mudlej.mjgallery.library.EditCommitFailure
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.library.EditCommitPhase
import com.mudlej.mjgallery.library.EditFrameOutput
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditOrientation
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
class VideoFrameFlowTest {
    private val dispatcher = StandardTestDispatcher()
    private val engine = FakeVideoEngine()
    private val coordinator = FakeCoordinator()
    private val models = Models()
    private val item = videoTile()
    private val id = operation()

    @BeforeEach fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    private fun idle() = dispatcher.scheduler.advanceUntilIdle()

    private fun opened(saved: SavedStateHandle = SavedStateHandle()) = models.video(engine, coordinator, saved).apply {
        open(item)
        idle()
    }

    private fun done(phase: EditCommitPhase = EditCommitPhase.DONE) =
        EditCommit(id, EditCommitMode.SAVE_COPY, phase, item.key, "VID_8_0m04s566.jpg", tile(99).key.takeIf { phase == EditCommitPhase.DONE },
            EditCommitFailure.PROVIDER_FAILED.takeIf { phase == EditCommitPhase.FAILED })

    @Test fun `the shown frame is saved as a photo copy with the recipe and the editor stays open`() {
        val model = opened()
        model.rotateRight()
        model.saveFrame()
        idle()
        assertTrue(model.state.value.frameSaving)
        assertFalse(model.state.value.canSave)
        assertFalse(model.state.value.canSaveFrame)
        val (recipe, frameUs) = engine.frames.single()
        assertEquals(4_566_667L, frameUs)
        assertEquals(EditOrientation(1), recipe.orientation)
        val request = coordinator.requests.single()
        assertEquals(EditCommitMode.SAVE_COPY, request.mode)
        assertEquals(EditMetadataPolicy.KEEP, request.metadata)
        assertEquals(EditFrameOutput("VID_8_0m04s566.jpg", 1_600_000_004_566L), request.frame)
        assertEquals(MediaKind.IMAGE, request.outputKind)
        assertEquals("image/jpeg", request.mimeType)
        assertTrue("suspend" !in engine.events)
        coordinator.progress(id).value = done()
        idle()
        assertFalse(model.state.value.frameSaving)
        assertEquals(EditorMessage.FRAME_SAVED, model.state.value.message)
        assertNull(model.state.value.exit)
        assertEquals(listOf(id), coordinator.acknowledged)
        assertTrue(engine.discarded.isEmpty())
        assertTrue(model.state.value.canSaveFrame)
    }

    @Test fun `an HDR frame says it was saved as a standard photo`() {
        engine.frameResult = engine.frameResult.map { it.copy(hdr = true) }
        val model = opened()
        model.saveFrame()
        idle()
        coordinator.progress(id).value = done()
        idle()
        assertEquals(EditorMessage.FRAME_SAVED_HDR, model.state.value.message)
    }

    @Test fun `a failed export or commit is reported and leaves nothing staged`() {
        engine.frameResult = EditError(EditFailure.UNDECODABLE).left()
        val model = opened()
        model.saveFrame()
        idle()
        assertEquals(EditorMessage.FRAME_FAILED, model.state.value.message)
        assertFalse(model.state.value.frameSaving)
        assertTrue(coordinator.requests.isEmpty())
        assertTrue(engine.discarded.isEmpty())
        model.messageShown()
        engine.frameResult = FakeVideoEngine().frameResult
        coordinator.commitResult = EditCommitFailure.BUSY.left()
        model.saveFrame()
        idle()
        assertEquals(EditorMessage.FRAME_FAILED, model.state.value.message)
        assertEquals(1, engine.discarded.size)
        model.messageShown()
        coordinator.commitResult = id.let { arrow.core.Either.Right(it) }
        model.saveFrame()
        idle()
        coordinator.progress(id).value = done(EditCommitPhase.FAILED)
        idle()
        assertEquals(EditorMessage.FRAME_FAILED, model.state.value.message)
        assertEquals(listOf(id), coordinator.acknowledged)
        assertEquals(1, engine.discarded.size)
    }

    @Test fun `without a shown picture nothing is exported`() {
        val model = opened()
        engine.sessions.single().shownFrame = null
        model.saveFrame()
        idle()
        assertTrue(engine.frames.isEmpty())
        assertEquals(EditorMessage.FRAME_FAILED, model.state.value.message)
    }

    @Test fun `one save at a time, and the editor neither closes nor saves while it runs`() {
        engine.frameGate = CompletableDeferred()
        val model = opened()
        model.setStart(2_000)
        model.commitTrim()
        model.saveFrame()
        model.saveFrame()
        idle()
        assertEquals(1, engine.frames.size)
        model.requestSave()
        model.requestClose()
        idle()
        assertTrue(engine.warningRequests.isEmpty())
        assertFalse(model.state.value.confirmingDiscard)
        assertNull(model.state.value.exit)
        model.setStart(3_000)
        model.commitTrim()
        assertEquals(3_000L, model.state.value.trim!!.trimStartMs)
        engine.frameGate!!.complete(Unit)
        idle()
        coordinator.progress(id).value = done()
        idle()
        assertTrue(model.state.value.canSave)
    }

    @Test fun `after process death a handed-off save is followed and an unfinished export is not repeated`() {
        val saved = SavedStateHandle()
        engine.frameGate = CompletableDeferred()
        val first = opened(saved)
        first.saveFrame()
        idle()
        assertEquals(true, saved.get<Boolean>("video.frame.exporting"))
        val restored = models.video(engine, coordinator, SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        idle()
        assertEquals(EditorMessage.FRAME_FAILED, restored.state.value.message)
        assertFalse(restored.state.value.frameSaving)
        assertEquals(1, engine.frames.size)
        engine.frameGate!!.complete(Unit)
        idle()
        assertEquals(id.value, saved.get<String>("video.frame.id"))
        val again = models.video(engine, coordinator, SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        idle()
        assertTrue(again.state.value.frameSaving)
        assertEquals(1, engine.frames.size)
        assertEquals(1, coordinator.requests.size)
        coordinator.progress(id).value = done()
        idle()
        assertEquals(EditorMessage.FRAME_SAVED, again.state.value.message)
        assertFalse(again.state.value.frameSaving)
    }
}
