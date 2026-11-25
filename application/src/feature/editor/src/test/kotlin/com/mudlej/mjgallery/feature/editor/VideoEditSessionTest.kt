package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.media.edit.AnimatedSource
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditStateFormat
import com.mudlej.mjgallery.media.edit.EditStateTags
import com.mudlej.mjgallery.media.edit.ToneColor
import com.mudlej.mjgallery.media.edit.VIDEO_MAX_PARTS
import com.mudlej.mjgallery.media.edit.VideoEdit
import com.mudlej.mjgallery.media.edit.VideoRange
import com.mudlej.mjgallery.media.edit.VideoSpeed
import java.io.File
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
class VideoEditSessionTest {
    private val dispatcher = StandardTestDispatcher()
    private val engine = FakeVideoEngine()
    private val coordinator = FakeCoordinator()
    private val models = Models()
    private val source = videoSource()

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

    private val VideoEditorViewModel.recipe get() = checkNotNull(state.value.recipe)
    private val VideoEditorViewModel.parts get() = checkNotNull(state.value.trim).parts

    private fun VideoEditorViewModel.splitAt(ms: Long) {
        scrub(ms)
        split()
    }

    private fun entry(parts: List<VideoRange>, aspect: EditorAspect = EditorAspect.FREE, speed: VideoSpeed = VideoSpeed.NORMAL) =
        EditorEntry(EditRecipe(EditCrop(10, 20, 1900, 1060), EditOrientation(3, true), ToneColor(warmth = 12),
            video = VideoEdit(parts, muted = true, volume = 170, speed = speed)), aspect)

    private fun twenty() = List(VIDEO_MAX_PARTS) { VideoRange(it * 500L, it * 500L + 400) }

    @Test fun `a video entry round trips every field and one that does not fit the video is refused`() {
        listOf(
            entry(listOf(VideoRange(0, 10_000))),
            entry(twenty(), EditorAspect.R16_9),
            entry(listOf(VideoRange(0, 1_000), VideoRange(1_000, 4_000), VideoRange(6_000, 9_500)), speed = VideoSpeed(25)),
        ).forEach { saved -> assertEquals(saved, VideoEntryFormat.decode(VideoEntryFormat.encode(saved), source)) }
        val good = entry(listOf(VideoRange(0, 2_000), VideoRange(3_000, 10_000)))
        assertNull(VideoEntryFormat.decode(VideoEntryFormat.encode(good), videoSource(durationMs = 9_999)))
        assertNull(VideoEntryFormat.decode(VideoEntryFormat.encode(good), videoSource(width = 1800)))
        assertNull(VideoEntryFormat.decode(VideoEntryFormat.encode(entry(listOf(VideoRange(0, 50), VideoRange(1_000, 2_000)))), source))
        assertNull(VideoEntryFormat.decode(EditorEntryFormat.encode(EditorEntry(EditRecipe(EditCrop(0, 0, 1920, 1080)))), source))
        val unknownAspect = EditStateFormat.encode(good.recipe) { section(EditStateTags.EDITOR_FIRST) { string("R5_4") } }
        assertNull(VideoEntryFormat.decode(unknownAspect, source))
        val later = EditStateFormat.encode(good.recipe) { section(0x0F00) { long(1) }; section(EditStateTags.EDITOR_FIRST + 9) { int(1) } }
        assertEquals(good, VideoEntryFormat.decode(later, source))
    }

    @Test fun `an animated entry is one range over the whole canvas and nothing else`() {
        val canvas = AnimatedSource(40, 30, 6, 550, "image/gif")
        val frames = gifFrames()
        val recipe = AnimatedEntryFormat.recipe(TrimSpan(100, 450), canvas)
        assertEquals(recipe, AnimatedEntryFormat.decode(EditStateFormat.encode(recipe), canvas, frames))
        assertEquals(TrimSpan(100, 450), AnimatedEntryFormat.span(recipe))
        listOf(
            recipe.copy(crop = EditCrop(0, 0, 40, 29)),
            recipe.copy(tone = ToneColor(exposure = 1)),
            recipe.copy(video = VideoEdit(listOf(VideoRange(0, 100), VideoRange(150, 450)))),
            recipe.copy(video = VideoEdit(100, 450, muted = true)),
            recipe.copy(video = VideoEdit(listOf(VideoRange(100, 450)), speed = VideoSpeed(200))),
            AnimatedEntryFormat.recipe(TrimSpan(100, 600), canvas),
            AnimatedEntryFormat.recipe(TrimSpan(500, 520), canvas),
            EditRecipe(EditCrop(0, 0, 40, 30)),
        ).forEach { assertNull(AnimatedEntryFormat.decode(EditStateFormat.encode(it), canvas, frames), it.toString()) }
    }

    @Test fun `history with parts compares part lists by value, and the log replays it`() {
        val history = SessionHistory(entry(listOf(VideoRange(0, 10_000))), EditorEntry::sameAs)
        assertFalse(history.commit(entry(listOf(VideoRange(0, 10_000)))))
        assertTrue(history.commit(entry(twenty())))
        assertFalse(history.commit(entry(twenty())))
        assertTrue(history.commit(entry(twenty().dropLast(1))))
        assertTrue(history.commit(entry(twenty().dropLast(1), EditorAspect.SQUARE)))
        assertEquals(entry(twenty().dropLast(1)), history.undo())
        assertEquals(entry(twenty()), history.undo())
        val replayed = history.entries().map { (at, value) -> at to checkNotNull(VideoEntryFormat.decode(VideoEntryFormat.encode(value), source)) }
        val restored = checkNotNull(SessionHistory.restore(replayed, history.position, EditorEntry::sameAs))
        assertEquals(history.committed, restored.committed)
        assertEquals(entry(twenty().dropLast(1)), restored.redo())
        assertEquals(entry(twenty().dropLast(1), EditorAspect.SQUARE), restored.redo())
    }

    @Test fun `three parts, the chosen part and the history position come back from the log after process death`() {
        val saved = SavedStateHandle()
        val first = opened(saved)
        first.splitAt(2_000)
        first.splitAt(5_000)
        first.removePart()
        first.undo()
        first.nextPart()
        idle()
        assertEquals(3, first.parts.size)
        assertEquals(2, first.state.value.part)
        val second = opened(saved.copied())
        assertNull(second.state.value.message)
        assertEquals(first.recipe, second.recipe)
        assertEquals(2, second.state.value.part)
        assertTrue(second.state.value.parted)
        assertTrue(second.state.value.canUndo && second.state.value.canRedo)
        assertEquals(2, saved.get<Int>("editor.position"))
        second.redo()
        assertEquals(2, second.parts.size)
        second.undo(); second.undo(); second.undo()
        assertEquals(listOf(VideoRange(0, 10_000)), second.parts)
        assertFalse(second.state.value.canUndo)
    }

    @Test fun `a history step with twenty parts only queues its write`() {
        val saved = SavedStateHandle()
        val model = opened(saved)
        (1 until VIDEO_MAX_PARTS).forEach { model.splitAt(it * 500L) }
        idle()
        assertEquals(VIDEO_MAX_PARTS, model.parts.size)
        val log = File(models.sessionRoot, "${saved.get<String>("editor.session")}/history.log")
        val before = log.length()
        model.removePart()
        assertEquals(before, log.length())
        idle()
        assertTrue(log.length() > before)
        val second = opened(saved.copied())
        assertEquals(model.recipe, second.recipe)
        assertEquals(VIDEO_MAX_PARTS - 1, second.parts.size)
    }

    @Test fun `saved edits that cannot be read back say so and open the video unedited`() {
        val saved = SavedStateHandle()
        val first = opened(saved)
        first.splitAt(2_000)
        first.splitAt(5_000)
        first.setAspect(EditorAspect.SQUARE)
        idle()
        val id = checkNotNull(saved.get<String>("editor.session"))
        val log = File(models.sessionRoot, "$id/history.log")
        val bytes = log.readBytes()
        listOf<(SavedStateHandle) -> Unit>(
            { it["editor.position"] = 9 },
            { it["editor.format"] = 99 },
            { it.remove<Int>("editor.position") },
            { log.writeBytes(bytes.copyOf().also { b -> b[12] = (b[12] + 1).toByte() }) },
            { log.delete() },
        ).forEach { damage ->
            checkNotNull(log.parentFile).mkdirs()
            log.writeBytes(bytes)
            val copy = saved.copied().also(damage)
            val restored = opened(copy)
            assertEquals(EditorMessage.EDITS_NOT_RESTORED, restored.state.value.message)
            assertEquals(source.fullRecipe(), restored.recipe)
            assertEquals(0, restored.state.value.part)
            assertFalse(restored.state.value.parted)
            assertEquals(EditorAspect.FREE, restored.state.value.aspect)
            assertFalse(restored.state.value.canUndo)
            assertNull(copy.get<String>("editor.session"))
            restored.messageShown()
            assertNull(restored.state.value.message)
        }
    }

    @Test fun `closing the editor discards its session, sessions are swept when it opens, and a cleared model keeps its own`() {
        val stale = File(models.sessionRoot, "00000000-0000-4000-8000-000000000000").apply { mkdirs() }
        File(stale, "history.log").apply { writeBytes(ByteArray(8)) }.setLastModified(System.currentTimeMillis() - 2 * DAY_MS)
        stale.setLastModified(System.currentTimeMillis() - 2 * DAY_MS)
        val saved = SavedStateHandle()
        val first = opened(saved)
        assertFalse(stale.exists())
        first.setMuted(true)
        idle()
        val folder = File(models.sessionRoot, checkNotNull(saved.get<String>("editor.session")))
        models.clear()
        idle()
        assertTrue(folder.exists())
        val second = opened(saved.copied())
        assertTrue(checkNotNull(second.state.value.trim).muted)
        second.requestClose()
        second.confirmDiscard()
        models.clear()
        idle()
        assertFalse(folder.exists())
    }

    private companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000
    }
}
