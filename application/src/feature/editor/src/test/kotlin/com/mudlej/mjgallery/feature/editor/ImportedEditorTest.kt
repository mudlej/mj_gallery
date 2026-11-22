package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.EditCommit
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.library.EditCommitPhase
import com.mudlej.mjgallery.library.EditOrigin
import com.mudlej.mjgallery.media.edit.GIF_MIME_TYPE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ImportedEditorTest {
    private val dispatcher = StandardTestDispatcher()
    private val coordinator = FakeCoordinator()
    private val models = Models()
    private val id = operation()
    private val result = tile(99).key

    @BeforeEach fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    private fun idle() = dispatcher.scheduler.advanceUntilIdle()

    private fun imported(kind: MediaKind = MediaKind.IMAGE, mime: String = "image/jpeg") =
        EditSubject.Imported("/inbox/slot/source.bin", "holiday.jpg", kind, mime, 1234, 5678, 1_600_000_000_000L)

    private fun savesOnlyAsACopy(subject: EditSubject.Imported, state: () -> EditorCommitStage, replace: () -> ReplaceOffer,
        request: () -> Unit, actions: CommitActions, exit: () -> EditorExit?) {
        request()
        idle()
        assertEquals(EditorCommitStage.Choosing, state())
        assertEquals(ReplaceOffer.CopyOnly, replace())
        assertTrue(coordinator.offers.isEmpty(), "Replace original is not even asked about")
        actions.chooseReplace(true)
        idle()
        assertEquals(EditorCommitStage.Choosing, state())
        assertTrue(coordinator.consents.isEmpty() && coordinator.requests.isEmpty())
        actions.setMetadata(EditMetadataPolicy.REMOVE)
        actions.chooseCopy()
        idle()
        val sent = coordinator.requests.single()
        assertEquals(subject, sent.source)
        assertEquals(EditOrigin.IMPORTED, sent.origin)
        assertEquals(EditCommitMode.SAVE_COPY, sent.mode)
        assertEquals(EditMetadataPolicy.REMOVE, sent.metadata)
        coordinator.progress(id).value = EditCommit(id, EditCommitMode.SAVE_COPY, EditCommitPhase.DONE, null, subject.displayName, result)
        idle()
        assertEquals(EditorExit(EditorResult(EditCommitMode.SAVE_COPY, result)), exit())
        assertTrue(coordinator.consents.isEmpty())
    }

    @Test fun `the photo editor opens an imported file and saves it only as a copy`() {
        val engine = FakeEngine()
        val subject = imported()
        val model = models.editor(engine, coordinator).apply { open(subject); setViewport(800, 600) }
        idle()
        assertEquals(EditorLoad.Ready, model.state.value.load)
        assertEquals(subject, model.state.value.item)
        model.rotateRight()
        savesOnlyAsACopy(subject, { model.state.value.commit }, { model.state.value.replace }, model::requestSave, model,
            { model.state.value.exit })
        assertEquals(listOf<EditSubject>(subject, subject), engine.subjects)
    }

    @Test fun `the video editor opens an imported file and saves it only as a copy`() {
        val engine = FakeVideoEngine()
        val subject = imported(MediaKind.VIDEO, "video/mp4")
        val model = models.video(engine, coordinator).apply { open(subject) }
        idle()
        assertEquals(EditorLoad.Ready, model.state.value.load)
        model.setStart(2_000)
        model.commitTrim()
        savesOnlyAsACopy(subject, { model.state.value.commit }, { model.state.value.replace }, model::requestSave, model,
            { model.state.value.exit })
        assertEquals(listOf<EditSubject>(subject, subject), engine.subjects)
    }

    @Test fun `the GIF editor opens an imported file and saves it only as a copy`() {
        val engine = FakeAnimatedEngine()
        val subject = imported(MediaKind.IMAGE, GIF_MIME_TYPE)
        val model = models.animated(engine, coordinator).apply { open(subject) }
        idle()
        model.stepStart(1)
        model.commitTrim()
        savesOnlyAsACopy(subject, { model.state.value.commit }, { model.state.value.replace }, model::requestSave, model,
            { model.state.value.exit })
        assertEquals(listOf<EditSubject>(subject, subject), engine.subjects)
    }

    @Test fun `an imported subject and its pending commit survive process death`() {
        val engine = FakeEngine()
        val subject = imported()
        val saved = SavedStateHandle()
        val model = models.editor(engine, coordinator, saved).apply { open(subject); setViewport(800, 600) }
        idle()
        model.rotateRight()
        model.requestSave()
        idle()
        model.chooseCopy()
        idle()
        assertEquals(EditorCommitStage.Committing(EditCommitMode.SAVE_COPY, id), model.state.value.commit)
        val restored = models.editor(engine, coordinator, SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        assertEquals(subject, restored.state.value.item)
        assertEquals(EditorCommitStage.Committing(EditCommitMode.SAVE_COPY, id), restored.state.value.commit)
        restored.setViewport(800, 600)
        idle()
        assertEquals(EditorLoad.Ready, restored.state.value.load)
        coordinator.progress(id).value = EditCommit(id, EditCommitMode.SAVE_COPY, EditCommitPhase.DONE, null, subject.displayName, result)
        idle()
        assertEquals(EditorExit(EditorResult(EditCommitMode.SAVE_COPY, result)), restored.state.value.exit)
    }
}
