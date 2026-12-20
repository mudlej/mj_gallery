package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditDetail
import com.mudlej.mjgallery.media.edit.LookChoice
import com.mudlej.mjgallery.media.edit.Looks
import com.mudlej.mjgallery.media.edit.ToneColor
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
class EditorLooksTest {
    private val dispatcher = StandardTestDispatcher()
    private val engine = FakeEngine()
    private val models = Models()

    @BeforeEach fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    private fun idle() = dispatcher.scheduler.advanceUntilIdle()

    private fun opened(): EditorViewModel = models.editor(engine, FakeCoordinator(), SavedStateHandle()).apply {
        open(tile())
        setViewport(1080, 900)
        idle()
    }

    private fun EditorViewModel.recipe() = checkNotNull(state.value.recipe)

    @Test fun `thumbnails are drawn once per picture before light and colour, crop and turns, and not for a look`() {
        val model = opened()
        val session = engine.sessions.single()
        model.lookThumbnails.request(model.recipe(), 150)
        idle()
        assertEquals(1, session.looks.size)
        assertEquals(Looks.all.size, session.looks.single().second.size)
        assertEquals(Looks.all.size, model.lookThumbnails.strip.value?.thumbnails?.size)
        val warm = checkNotNull(Looks.byId("warm"))
        model.change { Looks.apply(it, warm, 100, ::newGrainSeed) }
        model.finishChange()
        model.lookThumbnails.request(model.recipe(), 150)
        idle()
        assertEquals(1, session.looks.size)
        model.change { it.copy(detail = EditDetail(sharpness = 20)) }
        model.finishChange()
        model.lookThumbnails.request(model.recipe(), 150)
        model.cropEdge(CropEdge.LEFT, 30)
        model.commitCrop()
        model.lookThumbnails.request(model.recipe(), 150)
        idle()
        model.rotateRight()
        model.lookThumbnails.request(model.recipe(), 150)
        idle()
        assertEquals(3, session.looks.size)
        assertTrue(session.looks.all { (base, _) -> base.tone.isIdentity && base.finish.vignette == 0 && base.finish.grain == 0 })
        assertEquals(1, session.looks.last().first.orientation.quarterTurns)
        val film = session.looks.last().second[Looks.all.indexOf(Looks.byId("film"))]
        assertEquals(Looks.byId("film")!!.tone(100), film.tone)
        assertEquals(20, film.detail.sharpness)
    }

    @Test fun `a failed or short look render clears the strip and allows a retry`() {
        val model = opened()
        val session = engine.sessions.single()
        model.lookThumbnails.request(model.recipe(), 150)
        idle()
        assertTrue(model.lookThumbnails.strip.value != null)
        session.looksFailure = IllegalStateException("render failed")
        model.change { it.copy(detail = EditDetail(sharpness = 20)) }
        model.finishChange()
        model.lookThumbnails.request(model.recipe(), 150)
        idle()
        assertNull(model.lookThumbnails.strip.value)
        session.looksFailure = null
        session.lookCount = 2
        model.rotateRight()
        model.lookThumbnails.request(model.recipe(), 150)
        idle()
        assertNull(model.lookThumbnails.strip.value)
        session.lookCount = null
        model.lookThumbnails.request(model.recipe(), 150)
        idle()
        assertTrue(model.lookThumbnails.strip.value != null)
        assertEquals(4, session.looks.size)
    }

    @Test fun `a look and a strength change are one undo step each, and a moved slider unmarks the look`() {
        val model = opened()
        val warm = checkNotNull(Looks.byId("warm"))
        model.change { Looks.apply(it, warm, 100, ::newGrainSeed) }
        model.finishChange()
        assertEquals(LookChoice(warm, 100), Looks.match(model.recipe()))
        for (strength in 99 downTo 60) model.change { Looks.apply(it, warm, strength, ::newGrainSeed) }
        model.finishChange()
        assertEquals(LookChoice(warm, 60), Looks.match(model.recipe(), listOf(LookChoice(warm, 60))))
        model.setTone(ToneField.EXPOSURE, 12)
        model.commitTone()
        assertEquals(null, Looks.match(model.recipe(), listOf(LookChoice(warm, 60))))
        model.undo()
        assertEquals(LookChoice(warm, 60), Looks.match(model.recipe(), listOf(LookChoice(warm, 60))))
        model.undo()
        assertEquals(warm, Looks.match(model.recipe(), listOf(LookChoice(warm, 60)))?.look)
        assertEquals(warm.tone(100), model.recipe().tone)
        model.undo()
        assertEquals(Looks.NONE, Looks.match(model.recipe())?.look)
        assertFalse(model.state.value.canUndo)
    }
}
