package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.media.edit.ToneColor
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
class VideoEditorToneTest {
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
    private val VideoEditorViewModel.tone get() = checkNotNull(state.value.recipe).tone
    private val session get() = engine.sessions.last()

    @Test fun `the tabs run trim, crop, audio, speed, looks and adjust, which has no Detail part`() {
        assertEquals(listOf("trim", "crop", "audio", "speed", "looks", "adjust"), videoTools.map { it.tool.id })
        assertEquals(listOf(AdjustPart.LIGHT, AdjustPart.COLOR), VIDEO_ADJUST_PARTS)
    }

    @Test fun `a look writes only its light and colour values as one step, and is recognised from them`() {
        val model = opened()
        val look = com.mudlej.mjgallery.media.edit.Looks.all.first { it.id == "film" }
        model.setWholeTone(look.tone(60))
        model.commitTone()
        assertEquals(look.tone(60), model.tone)
        assertEquals(look, com.mudlej.mjgallery.media.edit.Looks.match(model.tone)?.look)
        assertEquals(look.tone(60), session.tones.last())
        model.undo()
        assertEquals(ToneColor.IDENTITY, model.tone)
    }

    @Test fun `a slider changes the preview at once and one drag is one history step`() {
        val model = opened()
        assertEquals(listOf(ToneColor.IDENTITY), session.tones)
        model.setTone(ToneField.BRIGHTNESS, 10)
        model.setTone(ToneField.BRIGHTNESS, 25)
        model.setTone(ToneField.BRIGHTNESS, 25)
        model.commitTone()
        model.setTone(ToneField.WARMTH, 140)
        model.commitTone()
        assertEquals(ToneColor(brightness = 25, warmth = 100), model.tone)
        assertEquals(listOf(ToneColor.IDENTITY, ToneColor(brightness = 10), ToneColor(brightness = 25),
            ToneColor(brightness = 25, warmth = 100)), session.tones)
        assertTrue(model.state.value.changed)
        model.undo()
        assertEquals(ToneColor(brightness = 25), model.tone)
        model.undo()
        assertEquals(ToneColor.IDENTITY, model.tone)
        assertFalse(model.state.value.changed)
        assertEquals(ToneColor.IDENTITY, session.tones.last())
    }

    @Test fun `a saved Light or Colour tab opens Adjust and its id is replaced`() {
        listOf("light", "colour").forEach { old ->
            val saved = SavedStateHandle(mapOf("video.tool" to old))
            assertEquals(VideoEditorTool.ADJUST, opened(saved).state.value.tool, old)
            assertEquals("adjust", saved.get<String>("video.tool"), old)
        }
        assertEquals(VideoEditorTool.SPEED, opened(SavedStateHandle(mapOf("video.tool" to "speed"))).state.value.tool)
    }

    @Test fun `light and colour survive process death and reach the new preview`() {
        val saved = SavedStateHandle()
        val first = opened(saved)
        first.selectTool(VideoEditorTool.ADJUST)
        first.setTone(ToneField.SATURATION, -40)
        first.commitTone()
        first.setTone(ToneField.EXPOSURE, 30)
        first.commitTone()
        val second = opened(saved.copied())
        assertEquals(ToneColor(exposure = 30, saturation = -40), second.tone)
        assertEquals(VideoEditorTool.ADJUST, second.state.value.tool)
        assertEquals(listOf(ToneColor(exposure = 30, saturation = -40)), session.tones)
        second.undo()
        assertEquals(ToneColor(saturation = -40), second.tone)
    }

    @Test fun `the saved recipe carries light and colour, and reset clears them`() {
        val model = opened()
        model.setTone(ToneField.CONTRAST, 20)
        model.commitTone()
        model.requestSave()
        idle()
        assertEquals(ToneColor(contrast = 20), engine.warningRequests.last().tone)
        model.chooseCopy()
        idle()
        assertEquals(ToneColor(contrast = 20), engine.exports.last().tone)
        assertEquals(EditMetadataPolicy.KEEP, engine.policies.last())
        val other = opened()
        other.setTone(ToneField.TINT, -5)
        other.commitTone()
        other.reset()
        assertEquals(ToneColor.IDENTITY, other.tone)
    }

    @Test fun `a saved frame is asked for with the shown light and colour`() {
        val model = opened()
        model.setTone(ToneField.WARMTH, 35)
        model.commitTone()
        model.saveFrame()
        idle()
        assertEquals(ToneColor(warmth = 35), engine.frames.last().first.tone)
    }
}
