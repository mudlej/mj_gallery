package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.media.edit.VideoRange
import com.mudlej.mjgallery.media.edit.VideoSpeed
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
class VideoEditorSpeedTest {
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

    private fun SavedStateHandle.copied() = SavedStateHandle(keys().associateWith { get<Any>(it) })
    private val VideoEditorViewModel.trim get() = checkNotNull(state.value.trim)
    private val session get() = engine.sessions.last()

    @Test fun `a speed is one history step, reaches the preview and undoes`() {
        val model = opened()
        assertEquals(listOf(VideoSpeed.NORMAL), session.speeds)
        model.setSpeed(VideoSpeed(200))
        assertEquals(VideoSpeed(200), model.trim.speed)
        assertTrue(model.state.value.changed && model.state.value.canUndo)
        assertEquals(VideoSpeed(200), session.speeds.last())
        model.setSpeed(VideoSpeed(200))
        assertEquals(2, session.speeds.size)
        model.undo()
        assertEquals(VideoSpeed.NORMAL, model.trim.speed)
        assertEquals(VideoSpeed.NORMAL, session.speeds.last())
        assertFalse(model.state.value.changed)
        model.redo()
        assertEquals(VideoSpeed(200), session.speeds.last())
        model.reset()
        assertEquals(VideoSpeed.NORMAL, model.trim.speed)
    }

    @Test fun `the saved length is the result's and positions stay the source's`() {
        val model = opened()
        model.setStart(1_000); model.commitTrim()
        model.setSpeed(VideoSpeed(50))
        assertEquals(18_000L, model.state.value.resultLengthMs)
        assertEquals(1_000L, model.trim.trimStartMs)
        model.setSpeed(VideoSpeed(300))
        assertEquals(3_000L, model.state.value.resultLengthMs)
        model.setSpeed(VideoSpeed(75))
        assertEquals(12_000L, model.state.value.resultLengthMs)
    }

    @Test fun `a speed is refused while a part would be shorter than a result of 100 ms`() {
        val model = opened()
        model.setEnd(300); model.commitTrim()
        assertTrue(model.state.value.allows(VideoSpeed(300)))
        assertFalse(model.state.value.allows(VideoSpeed(400)))
        model.setSpeed(VideoSpeed(400))
        assertEquals(VideoSpeed.NORMAL, model.trim.speed)
        model.setSpeed(VideoSpeed(300))
        assertEquals(VideoSpeed(300), model.trim.speed)
        model.setStart(0); model.setEnd(100); model.commitTrim()
        assertEquals(300L, model.trim.parts.single().lengthMs, "the end keeps a 300 ms source stretch at 3x")
    }

    @Test fun `the speed survives process death through the session store`() {
        val saved = SavedStateHandle()
        val first = opened(saved)
        first.selectTool(VideoEditorTool.SPEED)
        first.setSpeed(VideoSpeed(25))
        val second = opened(saved.copied())
        assertEquals(VideoSpeed(25), second.trim.speed)
        assertEquals(VideoEditorTool.SPEED, second.state.value.tool)
        assertEquals(listOf(VideoSpeed(25)), engine.sessions.last().speeds)
        second.undo()
        assertEquals(VideoSpeed.NORMAL, second.trim.speed)
        assertEquals(listOf(VideoRange(0, 10_000)), second.trim.parts)
    }

    @Test fun `the speed goes to the save with the parts`() {
        val model = opened()
        model.setSpeed(VideoSpeed(150))
        model.requestSave()
        idle()
        assertEquals(VideoSpeed(150), engine.warningRequests.last().video?.speed)
    }
}
