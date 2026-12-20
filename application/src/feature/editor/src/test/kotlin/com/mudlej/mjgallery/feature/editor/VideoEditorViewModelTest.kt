package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.VideoEdit
import com.mudlej.mjgallery.media.edit.session.EDIT_SESSION_HISTORY_LIMIT
import java.util.Locale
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
class VideoEditorViewModelTest {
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

    private val VideoEditorViewModel.trim get() = checkNotNull(state.value.trim)
    private fun SavedStateHandle.copied() = SavedStateHandle(keys().associateWith { get<Any>(it) })
    private val VideoEditorViewModel.recipe get() = checkNotNull(state.value.recipe)
    private val session get() = engine.sessions.last()

    @Test fun `opening starts with the whole video and puts the session in step`() {
        val model = opened()
        assertEquals(EditorLoad.Ready, model.state.value.load)
        assertEquals(EditRecipe(EditCrop(0, 0, 1920, 1080), video = VideoEdit(0, 10_000)), model.recipe)
        assertFalse(model.state.value.changed)
        assertEquals(listOf(0L to 10_000L), session.ranges)
        assertEquals(listOf(false to 100), session.audio)
        assertTrue(session.seeks.isEmpty())
        assertSame(session, model.frameSession.value)
        session.seekTo(1234)
        idle()
        assertEquals(1234, model.playback.value.positionMs)
        model.open(videoTile())
        idle()
        assertEquals(1, engine.sessions.size)
    }

    @Test fun `open failures are typed and an unusable source is unreadable`() {
        engine.openFailure = EditError(EditFailure.UNSUPPORTED)
        assertEquals(EditorLoad.Failed(EditorLoadFailure.UNSUPPORTED), opened().state.value.load)
        engine.openFailure = EditError(EditFailure.NO_MEMORY, 9, 1)
        assertEquals(EditorLoad.Failed(EditorLoadFailure.NO_MEMORY, 9, 1), opened().state.value.load)
        engine.openFailure = EditError(EditFailure.UNDECODABLE)
        assertEquals(EditorLoad.Failed(EditorLoadFailure.UNDECODABLE), opened().state.value.load)
        engine.openFailure = null
        engine.source = videoSource(durationMs = 0)
        assertEquals(EditorLoad.Failed(EditorLoadFailure.UNREADABLE), opened().state.value.load)
        assertTrue(engine.sessions.last().closed)
    }

    @Test fun `trim positions clamp to the video and keep the minimum length at both ends`() {
        val model = opened()
        model.setStart(-50)
        assertEquals(0, model.trim.trimStartMs)
        model.setStart(20_000)
        assertEquals(9_900, model.trim.trimStartMs)
        model.setEnd(0)
        assertEquals(10_000, model.trim.trimEndMs)
        model.setStart(0)
        model.setEnd(50)
        assertEquals(100, model.trim.trimEndMs)
        model.setStart(500)
        assertEquals(0, model.trim.trimStartMs)
        model.setEnd(40_000)
        assertEquals(10_000, model.trim.trimEndMs)
        engine.source = videoSource(durationMs = 4_000, frameDurationMs = 80.0)
        val slow = opened()
        slow.setStart(4_000)
        assertEquals(4_000 - 160, slow.trim.trimStartMs)
        engine.source = videoSource(durationMs = 60)
        val tiny = opened()
        tiny.setStart(30)
        tiny.setEnd(10)
        assertEquals(VideoEdit(0, 60), tiny.trim)
    }

    @Test fun `frame steps move by the rounded frame duration and seek to the edited edge`() {
        val model = opened()
        model.stepStart(1)
        assertEquals(33, model.trim.trimStartMs)
        model.stepStart(1)
        assertEquals(66, model.trim.trimStartMs)
        model.stepStart(3)
        assertEquals(166, model.trim.trimStartMs)
        assertEquals(listOf(33L, 66L, 166L), session.seeks)
        model.stepEnd(-1)
        assertEquals(9_966, model.trim.trimEndMs)
        assertEquals(9_933L, session.seeks.last())
        model.stepStart(-10)
        assertEquals(0, model.trim.trimStartMs)
        engine.source = videoSource(frameDurationMs = 40.0)
        val pal = opened()
        pal.stepStart(1)
        pal.stepStart(1)
        assertEquals(80, pal.trim.trimStartMs)
        pal.stepEnd(-2)
        assertEquals(9_920, pal.trim.trimEndMs)
        assertEquals(9_879L, engine.sessions.last().seeks.last())
        engine.source = videoSource(frameDurationMs = 1000.0 / 24)
        val film = opened()
        film.stepStart(1)
        assertEquals(41, film.trim.trimStartMs)
        film.stepStart(1)
        assertEquals(83, film.trim.trimStartMs)
        film.stepStart(-1)
        assertEquals(41, film.trim.trimStartMs)
    }

    @Test fun `the playhead actions use the current position and scrubbing is not an edit`() {
        val model = opened()
        model.scrub(4_321)
        assertFalse(model.state.value.canUndo)
        assertEquals(4_321L, session.seeks.last())
        model.startAtPlayhead()
        assertEquals(4_321, model.trim.trimStartMs)
        assertTrue(model.state.value.canUndo)
        model.scrub(8_000)
        model.endAtPlayhead()
        assertEquals(VideoEdit(4_321, 8_000), model.trim)
        model.scrub(4_350)
        model.endAtPlayhead()
        assertEquals(4_421, model.trim.trimEndMs)
        model.scrub(-5)
        assertEquals(0L, session.seeks.last())
        model.scrub(99_999)
        assertEquals(10_000L, session.seeks.last())
        model.undo(); model.undo(); model.undo()
        assertEquals(VideoEdit(0, 10_000), model.trim)
        assertFalse(model.state.value.canUndo)
    }

    @Test fun `play toggles and stopping the host pauses`() {
        val model = opened()
        model.togglePlay()
        assertTrue(session.playback.value.playing)
        model.togglePlay()
        assertFalse(session.playback.value.playing)
        model.togglePlay()
        model.hostStopped()
        assertFalse(session.playback.value.playing)
        assertEquals(2, session.pauses)
    }

    @Test fun `each completed interaction is one history entry`() {
        val model = opened()
        (1..40).forEach { model.setStart(it * 50L) }
        model.commitTrim()
        (1..6).forEach { _ -> model.stepEnd(-1) }
        model.commitTrim()
        assertEquals(9_800, model.trim.trimEndMs)
        model.setVolume(70); model.setVolume(40)
        model.commitVolume()
        model.setMuted(true)
        assertEquals(VideoEdit(2_000, 9_800, muted = true, volume = 40), model.trim)
        model.undo()
        assertEquals(VideoEdit(2_000, 9_800, volume = 40), model.trim)
        model.undo()
        assertEquals(VideoEdit(2_000, 9_800), model.trim)
        model.undo()
        assertEquals(VideoEdit(2_000, 10_000), model.trim)
        model.undo()
        assertEquals(VideoEdit(0, 10_000), model.trim)
        assertFalse(model.state.value.canUndo)
        model.commitTrim()
        assertFalse(model.state.value.canUndo)
    }

    @Test fun `undo and redo put the session range and audio back`() {
        val model = opened()
        model.setStart(1_000); model.commitTrim()
        model.setMuted(true)
        assertEquals(1_000L to 10_000L, session.ranges.last())
        assertEquals(true to 100, session.audio.last())
        model.undo()
        assertEquals(false to 100, session.audio.last())
        model.undo()
        assertEquals(0L to 10_000L, session.ranges.last())
        model.redo()
        assertEquals(1_000L to 10_000L, session.ranges.last())
        model.redo()
        assertEquals(true to 100, session.audio.last())
        model.reset()
        assertEquals(EditRecipe(EditCrop(0, 0, 1920, 1080), video = VideoEdit(0, 10_000)), model.recipe)
        assertEquals(0L to 10_000L, session.ranges.last())
        assertEquals(false to 100, session.audio.last())
        assertFalse(model.state.value.changed)
    }

    @Test fun `volume is ignored while muted and the audio preview follows`() {
        val model = opened()
        model.setMuted(true)
        model.setVolume(140)
        assertEquals(100, model.trim.volume)
        model.setMuted(false)
        model.setVolume(35)
        model.commitVolume()
        assertEquals(false to 35, session.audio.last())
        model.setMuted(true)
        model.setVolume(80)
        assertEquals(35, model.trim.volume)
        assertEquals(true to 35, session.audio.last())
        assertTrue(model.state.value.changed)
    }

    @Test fun `volume goes up to twice full, clamps there and each drag is one history entry`() {
        val model = opened()
        model.setVolume(150); model.setVolume(170)
        model.commitVolume()
        assertEquals(170, model.trim.volume)
        assertEquals(false to 170, session.audio.last())
        model.setVolume(999)
        model.commitVolume()
        assertEquals(200, model.trim.volume)
        assertEquals(false to 200, session.audio.last())
        model.setVolume(-5)
        model.commitVolume()
        assertEquals(0, model.trim.volume)
        model.undo()
        assertEquals(200, model.trim.volume)
        model.undo()
        assertEquals(170, model.trim.volume)
        assertEquals(false to 170, session.audio.last())
        model.undo()
        assertEquals(100, model.trim.volume)
        assertFalse(model.state.value.changed)
        model.redo()
        assertEquals(170, model.trim.volume)
        assertTrue(model.state.value.changed)
    }

    @Test fun `a boosted volume survives process death and edits that no longer fit the video are refused`() {
        val saved = SavedStateHandle()
        val first = opened(saved)
        first.setVolume(200); first.commitVolume()
        val second = opened(saved.copied())
        assertEquals(200, second.trim.volume)
        assertEquals(false to 200, engine.sessions.last().audio.single())
        assertTrue(second.state.value.canUndo)
        second.undo()
        assertEquals(100, second.trim.volume)
        assertNull(second.state.value.message)
        engine.source = videoSource(durationMs = 9_000)
        val shorter = opened(saved.copied())
        assertEquals(EditRecipe(EditCrop(0, 0, 1920, 1080), video = VideoEdit(0, 9_000)), shorter.recipe)
        assertEquals(EditorMessage.EDITS_NOT_RESTORED, shorter.state.value.message)
        assertFalse(shorter.state.value.canUndo)
    }

    @Test fun `crop sizes stay even through edges, nudges, drags, aspects and turns`() {
        val model = opened()
        fun even() = with(model.recipe.crop) { assertTrue(width % 2 == 0 && height % 2 == 0, "$this") }
        model.cropEdge(CropEdge.LEFT, 101); model.commitCrop(); even()
        model.nudgeEdge(CropEdge.RIGHT, -2); model.commitCrop(); even()
        model.cropDrag(CropHandle.BOTTOM_RIGHT, -333.3f, -211.7f); model.commitCrop(); even()
        model.setAspect(EditorAspect.R4_3); even()
        model.setAspect(EditorAspect.FREE)
        val stored = model.recipe.crop
        model.rotateRight()
        assertEquals(stored, model.recipe.crop)
        assertEquals(EditOrientation(1), model.recipe.orientation)
        model.cropEdge(CropEdge.TOP, 77); model.commitCrop(); even()
        model.flipHorizontal(); even()
        assertEquals(EditOrientation(3, mirrored = true), model.recipe.orientation)
        assertEquals(VideoEdit(0, 10_000), model.trim)
    }

    @Test fun `thumbnails load once per source`() {
        val model = opened()
        model.loadThumbnails(12, 96)
        model.loadThumbnails(20, 96)
        idle()
        assertEquals(listOf(12 to 96), session.thumbnailRequests)
        assertEquals(12, model.thumbnails.value?.size)
    }

    @Test fun `video look thumbnails retry after a failed load`() {
        val model = opened()
        val current = session
        current.thumbnailsFailure = IllegalStateException("failed")
        model.loadLookThumbnails(96)
        idle()
        assertNull(model.lookThumbnails.value)
        current.thumbnailsFailure = null
        model.loadLookThumbnails(96)
        idle()
        assertEquals(listOf(1 to 96, 1 to 96), current.thumbnailRequests)
    }

    @Test fun `recipe, tool, aspect and the whole history survive process death`() {
        val saved = SavedStateHandle()
        val first = opened(saved)
        first.selectTool(VideoEditorTool.AUDIO)
        first.setAspect(EditorAspect.SQUARE)
        first.setStart(1_250); first.commitTrim()
        first.setVolume(60); first.commitVolume()
        first.setMuted(true)
        first.rotateLeft()
        first.undo()
        val restored = saved.copied()
        val second = opened(restored)
        assertEquals(first.recipe, second.recipe)
        assertEquals(VideoEditorTool.AUDIO, second.state.value.tool)
        assertEquals(EditorAspect.SQUARE, second.state.value.aspect)
        assertTrue(second.state.value.canUndo && second.state.value.canRedo)
        assertEquals(1_250L to 10_000L, engine.sessions.last().ranges.single())
        assertEquals(true to 60, engine.sessions.last().audio.single())
        assertEquals(1_250L, engine.sessions.last().seeks.single())
        second.redo()
        assertEquals(EditOrientation(3), second.recipe.orientation)
        (1..120).forEach { second.setStart(it * 10L); second.commitTrim() }
        val third = opened(restored.copied())
        assertEquals(second.recipe, third.recipe)
        repeat(EDIT_SESSION_HISTORY_LIMIT) { third.undo() }
        assertEquals(VideoEdit(200, 10_000, muted = true, volume = 60), third.trim)
        assertFalse(third.state.value.canUndo)
        assertEquals(setOf("video.tool", "video.aspect", "video.part", "editor.session", "editor.format", "editor.position"),
            restored.keys().filterNot { it.startsWith("editor.item.") }.toSet())
    }

    @Test fun `clearing the model closes the session`() {
        opened()
        models.clear()
        assertTrue(session.closed)
    }

    @Test fun `every video MIME type is offered to the editor and the engine open result decides`() {
        listOf("video/mp4", "video/quicktime", "video/3gpp", "video/webm", "video/x-matroska", "video/avi", "video/x-msvideo",
            "video/mp2t", "video/x-flv", "VIDEO/MP4").forEach { assertTrue(editable(videoTile(mime = it)), it) }
        listOf("image/jpeg", "application/octet-stream").forEach { assertFalse(editable(videoTile(mime = it)), it) }
        assertFalse(editable(tile(mime = "video/mp4", kind = MediaKind.IMAGE)))
        engine.openFailure = EditError(EditFailure.UNDECODABLE)
        assertEquals(EditorLoad.Failed(EditorLoadFailure.UNDECODABLE), opened().state.value.load)
    }

    @Test fun `trim times are m ss SSS with hours when needed in the locale's separator`() {
        val us = TrimTimeFormat(Locale.US)
        assertEquals("0:00.000", us.format(0))
        assertEquals("0:03.250", us.format(3_250))
        assertEquals("0:12.480", us.format(12_480))
        assertEquals("1:01.005", us.format(61_005))
        assertEquals("1:01:02.003", us.format(3_662_003))
        assertEquals("0:03,250", TrimTimeFormat(Locale.GERMANY).format(3_250))
    }

    @Test fun `use current position pauses first and takes the exact held position`() {
        val model = opened()
        model.togglePlay()
        session.seekTo(5_000)
        session.livePosition = 5_123
        model.startAtPlayhead()
        assertFalse(session.playback.value.playing)
        assertEquals(5_123, model.trim.trimStartMs)
        model.togglePlay()
        session.livePosition = 8_456
        model.endAtPlayhead()
        assertEquals(VideoEdit(5_123, 8_456), model.trim)
    }

    @Test fun `undo and redo bring the aspect choice back with the crop`() {
        val model = opened()
        model.setAspect(EditorAspect.SQUARE)
        assertEquals(EditorAspect.SQUARE, model.state.value.aspect)
        model.setAspect(EditorAspect.R16_9)
        model.undo()
        assertEquals(EditorAspect.SQUARE, model.state.value.aspect)
        model.undo()
        assertEquals(EditorAspect.FREE, model.state.value.aspect)
        assertEquals(EditCrop(0, 0, 1920, 1080), model.recipe.crop)
        model.redo()
        assertEquals(EditorAspect.SQUARE, model.state.value.aspect)
        assertEquals(1080, model.recipe.crop.width)
    }
}
