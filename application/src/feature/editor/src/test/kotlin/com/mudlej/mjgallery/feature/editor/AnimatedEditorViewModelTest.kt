package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.media.edit.AnimatedFailure
import com.mudlej.mjgallery.media.edit.session.EDIT_SESSION_HISTORY_LIMIT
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
class AnimatedEditorViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val engine = FakeAnimatedEngine()
    private val coordinator = FakeCoordinator()
    private val models = Models()

    @BeforeEach fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    private fun idle() = dispatcher.scheduler.advanceUntilIdle()

    private fun opened(saved: SavedStateHandle = SavedStateHandle()) = models.animated(engine, coordinator, saved).apply {
        open(gifTile())
        idle()
    }

    private val AnimatedEditorViewModel.trim get() = checkNotNull(state.value.trim)
    private val session get() = engine.sessions.last()

    @Test fun `opening keeps every frame, offers no save and puts the session in step`() {
        val model = opened()
        assertEquals(AnimatedLoad.Ready, model.state.value.load)
        assertEquals(TrimSpan(0, 550), model.trim)
        assertEquals(0..5, model.state.value.kept)
        assertFalse(model.state.value.changed)
        assertFalse(model.state.value.canSave)
        assertEquals(listOf(0L to 550L), session.ranges)
        assertTrue(session.seeks.isEmpty())
        assertSame(session, model.frameSession.value)
        session.seekTo(120)
        idle()
        assertEquals(120, model.playback.value.positionMs)
        model.open(gifTile())
        idle()
        assertEquals(1, engine.sessions.size)
    }

    @Test fun `a file the reader refuses gives its reason and no session`() {
        AnimatedFailure.entries.forEach { failure ->
            engine.openFailure = failure
            val model = opened()
            assertEquals(AnimatedLoad.Failed(failure), model.state.value.load)
            assertEquals(null, model.frameSession.value)
            model.requestSave()
            assertEquals(EditorCommitStage.None, model.state.value.commit)
        }
    }

    @Test fun `steps move by one shown frame and a frame without time moves with the next one`() {
        val model = opened()
        model.stepStart(1)
        assertEquals(100, model.trim.startMs)
        model.stepStart(1)
        assertEquals(150, model.trim.startMs)
        assertEquals(2..5, model.state.value.kept)
        model.stepStart(1)
        assertEquals(350, model.trim.startMs)
        assertEquals(listOf(100L, 150L, 350L), session.seeks)
        model.stepStart(1)
        assertEquals(350, model.trim.startMs)
        assertEquals(4..5, model.state.value.kept)
        model.stepStart(-1)
        assertEquals(150, model.trim.startMs)
        model.stepEnd(-1)
        assertEquals(450, model.trim.endMs)
        assertEquals(2..4, model.state.value.kept)
        assertEquals(350L, session.seeks.last())
        model.stepEnd(-1)
        assertEquals(450, model.trim.endMs)
        assertEquals(2..4, model.state.value.kept)
        assertEquals(listOf(0L to 550L, 100L to 550L, 150L to 550L, 350L to 550L, 150L to 550L, 150L to 450L), session.ranges)
    }

    @Test fun `the kept range never holds fewer than two shown frames`() {
        val model = opened()
        model.setEnd(10)
        assertEquals(150, model.trim.endMs)
        assertEquals(0..1, model.state.value.kept)
        model.setStart(140)
        assertEquals(0, model.trim.startMs)
        model.setEnd(550)
        model.setStart(549)
        assertEquals(350, model.trim.startMs)
        model.setEnd(0)
        assertEquals(550, model.trim.endMs)
        engine.frames = gifFrames(longArrayOf(0, 0, 100, 0, 100))
        val two = opened()
        two.setStart(50)
        two.setEnd(60)
        assertEquals(TrimSpan(0, 200), two.trim)
        assertFalse(two.state.value.canSave)
    }

    @Test fun `only a range that drops a frame can be saved`() {
        val model = opened()
        model.setEnd(500)
        assertEquals(0..5, model.state.value.kept)
        assertFalse(model.state.value.changed)
        model.setEnd(449)
        assertEquals(0..4, model.state.value.kept)
        assertTrue(model.state.value.canSave)
        model.setEnd(550)
        model.setStart(1)
        assertEquals(1..5, model.state.value.kept)
        assertTrue(model.state.value.changed)
    }

    @Test fun `undo, redo and reset walk the committed ranges`() {
        val model = opened()
        model.setStart(100)
        model.commitTrim()
        model.stepEnd(-1)
        model.commitTrim()
        assertEquals(TrimSpan(100, 450), model.trim)
        assertTrue(model.state.value.canUndo)
        model.undo()
        assertEquals(TrimSpan(100, 550), model.trim)
        assertTrue(model.state.value.canRedo)
        model.undo()
        assertEquals(TrimSpan(0, 550), model.trim)
        assertFalse(model.state.value.canUndo)
        model.redo()
        model.redo()
        assertEquals(TrimSpan(100, 450), model.trim)
        model.reset()
        assertEquals(TrimSpan(0, 550), model.trim)
        model.undo()
        assertEquals(TrimSpan(100, 450), model.trim)
        assertEquals(100L to 450L, session.ranges.last())
    }

    @Test fun `the range and its history come back after process death and a stale range is not used`() {
        val saved = SavedStateHandle()
        val first = opened(saved)
        first.setStart(150)
        first.commitTrim()
        first.stepEnd(-1)
        first.commitTrim()
        first.undo()
        val restored = models.animated(engine, coordinator, saved)
        assertEquals(EditSubject.Library(gifTile()), restored.state.value.item)
        restored.open(gifTile())
        idle()
        assertEquals(TrimSpan(150, 550), restored.trim)
        assertTrue(restored.state.value.canUndo)
        assertTrue(restored.state.value.canRedo)
        assertEquals(150L to 550L, engine.sessions.last().ranges.single())
        assertEquals(listOf(150L), engine.sessions.last().seeks)
        restored.redo()
        assertEquals(TrimSpan(150, 450), restored.trim)
        (1..120).forEach { restored.setStart(if (it % 2 == 0) 150 else 100); restored.commitTrim() }
        val again = models.animated(engine, coordinator, SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        again.open(gifTile())
        idle()
        assertEquals(restored.trim, again.trim)
        repeat(EDIT_SESSION_HISTORY_LIMIT) { again.undo() }
        assertFalse(again.state.value.canUndo)
        assertNull(again.state.value.message)
        engine.frames = gifFrames(longArrayOf(100, 50, 0, 200))
        val staleSaved = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        val stale = models.animated(engine, coordinator, staleSaved)
        stale.open(gifTile())
        idle()
        assertEquals(TrimSpan(0, 350), stale.trim)
        assertEquals(EditorMessage.EDITS_NOT_RESTORED, stale.state.value.message)
        assertTrue(staleSaved.keys().none { it in setOf("editor.session", "editor.format", "editor.position") })
        assertTrue(staleSaved.keys().filterNot { it.startsWith("editor.item.") }.isEmpty())
    }

    @Test fun `play, scrub and the playhead cut drive the session`() {
        val model = opened()
        model.togglePlay()
        assertTrue(session.playback.value.playing)
        model.togglePlay()
        assertFalse(session.playback.value.playing)
        model.scrub(9_999)
        assertEquals(550L, session.seeks.last())
        session.seekTo(360)
        model.startAtPlayhead()
        assertEquals(350, model.trim.startMs)
        assertTrue(model.state.value.canUndo)
        model.loadThumbnails(4, 48)
        idle()
        assertEquals(listOf(listOf(68_750L, 206_250L, 343_750L, 481_250L)), session.thumbnailRequests)
        assertEquals(4, model.thumbnails.value?.size)
    }

    @Test fun `closing an edited trim asks first and the session closes with the model`() {
        val model = opened()
        model.setStart(100)
        model.requestClose()
        assertTrue(model.state.value.confirmingDiscard)
        model.keepEditing()
        model.back()
        assertTrue(model.state.value.confirmingDiscard)
        model.confirmDiscard()
        assertEquals(EditorExit(null), model.state.value.exit)
        models.clear()
        assertTrue(session.closed)
    }
}
