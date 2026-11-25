package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.media.edit.VideoEdit
import com.mudlej.mjgallery.media.edit.VideoRange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VideoEditorPartsTest {
    private val dispatcher = StandardTestDispatcher()
    private val engine = FakeVideoEngine()
    private val coordinator = FakeCoordinator()
    private val models = Models()

    @BeforeEach fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    private fun idle() = dispatcher.scheduler.advanceUntilIdle()

    private fun opened(saved: SavedStateHandle = SavedStateHandle()) = models.video(engine, coordinator, saved).apply {
        open(videoTile())
        idle()
    }

    private val session get() = engine.sessions.last()
    private val VideoEditorViewModel.parts get() = checkNotNull(state.value.parts)
    private val VideoEditorViewModel.part get() = state.value.part

    private fun VideoEditorViewModel.splitAt(ms: Long) {
        scrub(ms)
        split()
    }

    private fun VideoEditorViewModel.three() {
        splitAt(2_000)
        splitAt(5_000)
        assertEquals(1, part)
    }

    @Test fun `split cuts the part under the playhead at a frame start and chooses the earlier piece`() {
        val model = opened()
        assertFalse(model.state.value.parted)
        model.togglePlay()
        model.scrub(3_010)
        assertTrue(model.canSplitAt(3_010))
        model.split()
        assertFalse(session.playback.value.playing)
        assertEquals(listOf(TrimSpan(0, 3_033), TrimSpan(3_033, 10_000)), model.parts)
        assertEquals(0, model.part)
        assertTrue(model.state.value.parted)
        assertTrue(model.state.value.canUndo)
        assertFalse(model.state.value.changed)
        assertEquals(listOf(VideoRange(0, 10_000)), session.parts.last())
        assertEquals(TrimSpan(0, 3_033), model.state.value.chosen)
        model.scrub(3_060)
        assertFalse(model.canSplitAt(3_060))
        model.split()
        assertEquals(2, model.parts.size)
    }

    @Test fun `removing a middle part keeps the rest, plays around it and is one history entry`() {
        val model = opened()
        model.three()
        model.removePart()
        assertEquals(listOf(TrimSpan(0, 2_000), TrimSpan(5_000, 10_000)), model.parts)
        assertEquals(1, model.part)
        assertEquals(listOf(VideoRange(0, 2_000), VideoRange(5_000, 10_000)), session.parts.last())
        assertTrue(model.state.value.changed)
        assertEquals(7_000L, checkNotNull(model.state.value.trim).lengthMs)
        model.scrub(3_000)
        assertFalse(model.canSplitAt(3_000))
        model.undo()
        assertEquals(listOf(TrimSpan(0, 2_000), TrimSpan(2_000, 5_000), TrimSpan(5_000, 10_000)), model.parts)
        assertEquals(1, model.part)
        assertEquals(listOf(VideoRange(0, 10_000)), session.parts.last())
        assertFalse(model.state.value.changed)
        model.redo()
        assertEquals(listOf(TrimSpan(0, 2_000), TrimSpan(5_000, 10_000)), model.parts)
        model.undo(); model.undo(); model.undo()
        assertEquals(listOf(TrimSpan(0, 10_000)), model.parts)
        assertFalse(model.state.value.canUndo)
        assertTrue(model.state.value.parted)
    }

    @Test fun `start, end, steps and the playhead act on the chosen part and stop at its neighbours`() {
        val model = opened()
        model.three()
        model.setStart(1_000)
        assertEquals(TrimSpan(2_000, 5_000), model.parts[1])
        model.setEnd(6_000)
        assertEquals(TrimSpan(2_000, 5_000), model.parts[1])
        model.setEnd(4_000)
        model.commitTrim()
        assertEquals(TrimSpan(2_000, 4_000), model.parts[1])
        model.stepStart(1)
        model.commitTrim()
        assertEquals(TrimSpan(2_033, 4_000), model.parts[1])
        assertEquals(2_033L, session.seeks.last())
        model.setStart(3_990)
        assertEquals(TrimSpan(3_900, 4_000), model.parts[1])
        model.scrub(4_500)
        model.endAtPlayhead()
        assertEquals(TrimSpan(3_900, 4_500), model.parts[1])
        model.scrub(7_000)
        model.endAtPlayhead()
        assertEquals(TrimSpan(3_900, 5_000), model.parts[1])
        model.previousPart()
        assertEquals(0, model.part)
        model.setEnd(3_000)
        assertEquals(TrimSpan(0, 3_000), model.parts[0])
        model.setEnd(4_000)
        assertEquals(TrimSpan(0, 3_900), model.parts[0])
        assertEquals(listOf(TrimSpan(0, 3_900), TrimSpan(3_900, 5_000), TrimSpan(5_000, 10_000)), model.parts)
    }

    @Test fun `arrows and the strip choose a part without making an edit`() {
        val model = opened()
        model.three()
        model.nextPart()
        assertEquals(2, model.part)
        assertEquals(5_000L, session.seeks.last())
        model.nextPart()
        assertEquals(2, model.part)
        model.previousPart(); model.previousPart(); model.previousPart()
        assertEquals(0, model.part)
        assertEquals(0L, session.seeks.last())
        model.choosePartAt(3_000)
        assertEquals(1, model.part)
        model.choosePartAt(9_999)
        assertEquals(2, model.part)
        model.removePart()
        model.choosePartAt(7_000)
        assertEquals(1, model.part)
        model.undo()
        assertEquals(2, model.part)
    }

    @Test fun `the last part cannot be removed and twenty parts is the cap`() {
        val model = opened()
        model.removePart()
        assertEquals(listOf(TrimSpan(0, 10_000)), model.parts)
        assertFalse(model.state.value.canUndo)
        (1..19).forEach { model.splitAt(it * 500L) }
        assertEquals(20, model.parts.size)
        model.scrub(9_800)
        assertFalse(model.canSplitAt(9_800))
        model.split()
        assertEquals(20, model.parts.size)
        repeat(19) { model.removePart() }
        assertEquals(1, model.parts.size)
        model.removePart()
        assertEquals(1, model.parts.size)
        assertTrue(model.state.value.changed)
    }

    @Test fun `the save exports every part and reset brings back the whole video`() {
        val model = opened()
        model.three()
        model.removePart()
        model.requestSave()
        idle()
        assertEquals(VideoEdit(listOf(VideoRange(0, 2_000), VideoRange(5_000, 10_000))), engine.warningRequests.last().video)
        model.dismissCommit()
        model.reset()
        assertEquals(listOf(TrimSpan(0, 10_000)), model.parts)
        assertEquals(0, model.part)
        assertFalse(model.state.value.parted)
    }

    @Test fun `parts, the chosen part and the parts row survive process death`() {
        val saved = SavedStateHandle()
        val first = opened(saved)
        first.three()
        first.removePart()
        first.nextPart()
        first.previousPart()
        val restored = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        val second = opened(restored)
        assertEquals(listOf(TrimSpan(0, 2_000), TrimSpan(5_000, 10_000)), second.parts)
        assertEquals(0, second.part)
        assertTrue(second.state.value.parted)
        assertEquals(listOf(VideoRange(0, 2_000), VideoRange(5_000, 10_000)), engine.sessions.last().parts.single())
        second.undo()
        assertEquals(3, second.parts.size)
        assertEquals(1, second.part)
    }
}
