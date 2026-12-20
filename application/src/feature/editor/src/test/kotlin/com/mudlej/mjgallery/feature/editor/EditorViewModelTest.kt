package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.media.edit.ContentHash
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditDetail
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditFinish
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.ImageRect
import com.mudlej.mjgallery.media.edit.MarkItem
import com.mudlej.mjgallery.media.edit.StrokeMark
import com.mudlej.mjgallery.media.edit.ToneColor
import java.io.File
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
class EditorViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val engine = FakeEngine()
    private val coordinator = FakeCoordinator()
    private val models = Models()

    @BeforeEach fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    private fun idle() = dispatcher.scheduler.advanceUntilIdle()

    private fun opened(saved: SavedStateHandle = SavedStateHandle()): EditorViewModel =
        models.editor(engine, coordinator, saved).apply {
            open(tile())
            setViewport(1080, 900)
            idle()
        }

    private val EditorViewModel.recipe get() = checkNotNull(state.value.recipe)
    private val EditorViewModel.display get() = checkNotNull(state.value.displayCrop)

    @Test fun `opening waits for the preview box, caps it at 2048 and starts with the full crop`() {
        val model = models.editor(engine, coordinator)
        model.open(tile())
        idle()
        assertTrue(engine.opened.isEmpty())
        assertEquals(EditorLoad.Loading, model.state.value.load)
        model.setViewport(4000, 1200)
        idle()
        assertEquals(listOf(2048 to 2048), engine.opened)
        assertEquals(EditorLoad.Ready, model.state.value.load)
        assertEquals(EditRecipe(EditCrop(0, 0, 400, 300)), model.recipe)
        assertFalse(model.state.value.changed)
        assertEquals(listOf(ToneColor.IDENTITY), engine.sessions.single().tones)
        assertSame(engine.sessions.single().rendered, model.preview.value?.bitmap)
        model.open(tile())
        idle()
        assertEquals(1, engine.opened.size)
    }

    @Test fun `each open failure is typed`() {
        listOf(
            EditError(EditFailure.UNSUPPORTED) to EditorLoad.Failed(EditorLoadFailure.UNSUPPORTED),
            EditError(EditFailure.UNREADABLE) to EditorLoad.Failed(EditorLoadFailure.UNREADABLE),
            EditError(EditFailure.SOURCE_CHANGED) to EditorLoad.Failed(EditorLoadFailure.UNREADABLE),
            EditError(EditFailure.NO_MEMORY, 900, 100) to EditorLoad.Failed(EditorLoadFailure.NO_MEMORY, 900, 100),
        ).forEach { (error, expected) ->
            engine.openFailure = error
            val model = opened()
            assertEquals(expected, model.state.value.load)
            assertNull(model.preview.value)
        }
    }

    @Test fun `a burst of tone changes renders at most once at a time and ends on the newest value`() {
        val model = opened()
        val session = engine.sessions.single()
        val gate = CompletableDeferred<Unit>()
        session.gate = gate
        model.setTone(ToneField.EXPOSURE, 10)
        idle()
        (11..40).forEach { model.setTone(ToneField.EXPOSURE, it) }
        idle()
        assertEquals(listOf(0, 10), session.tones.map { it.exposure })
        gate.complete(Unit)
        idle()
        assertEquals(listOf(0, 10, 40), session.tones.map { it.exposure })
        assertEquals(40, model.preview.value?.tone?.exposure)
        model.setTone(ToneField.EXPOSURE, 250)
        idle()
        assertEquals(100, model.recipe.tone.exposure)
    }

    @Test fun `geometry changes never re-render`() {
        val model = opened()
        model.rotateRight()
        model.flipHorizontal()
        model.cropEdge(CropEdge.LEFT, 50)
        model.commitCrop()
        idle()
        assertEquals(1, engine.sessions.single().tones.size)
    }

    @Test fun `a slider drag is one history entry and undo, redo and reset move through it`() {
        val model = opened()
        (1..25).forEach { model.setTone(ToneField.CONTRAST, it) }
        model.commitTone()
        assertTrue(model.state.value.canUndo)
        model.undo()
        assertEquals(ToneColor.IDENTITY, model.recipe.tone)
        assertFalse(model.state.value.canUndo)
        model.redo()
        assertEquals(25, model.recipe.tone.contrast)
        assertFalse(model.state.value.canRedo)
        model.rotateLeft()
        model.reset()
        assertEquals(EditRecipe(EditCrop(0, 0, 400, 300)), model.recipe)
        model.undo()
        assertEquals(EditOrientation(3), model.recipe.orientation)
        assertEquals(25, model.recipe.tone.contrast)
        idle()
        assertEquals(25, model.preview.value?.tone?.contrast)
    }

    @Test fun `a crop drag is one entry and history keeps at most 100 entries`() {
        val model = opened()
        (1..30).forEach { model.cropDrag(CropHandle.LEFT, it * 1.5f, 0f) }
        model.commitCrop()
        assertEquals(EditCrop(45, 0, 400, 300), model.recipe.crop)
        model.undo()
        assertEquals(EditCrop(0, 0, 400, 300), model.recipe.crop)
        assertFalse(model.state.value.canUndo)
        (1..105).forEach { model.setTone(ToneField.WARMTH, it % 100 - 50); model.commitTone() }
        var undos = 0
        while (model.state.value.canUndo) { model.undo(); undos++ }
        assertEquals(100, undos)
    }

    @Test fun `slow drags accumulate from the gesture start instead of losing sub-pixel steps`() {
        val model = opened()
        model.cropEdge(CropEdge.RIGHT, 200)
        model.commitCrop()
        (1..40).forEach { model.cropDrag(CropHandle.MOVE, it * 0.25f, 0f) }
        model.commitCrop()
        assertEquals(EditCrop(10, 0, 210, 300), model.recipe.crop)
        model.cropDrag(CropHandle.BOTTOM_RIGHT, -60.4f, -100.6f)
        model.commitCrop()
        assertEquals(EditCrop(10, 0, 150, 199), model.display)
    }

    @Test fun `rotate and flip keep the stored crop and move the display crop`() {
        val model = opened()
        model.cropEdge(CropEdge.LEFT, 100)
        model.commitCrop()
        val stored = EditCrop(100, 0, 400, 300)
        assertEquals(stored, model.recipe.crop)
        model.rotateRight()
        assertEquals(stored, model.recipe.crop)
        assertEquals(com.mudlej.mjgallery.media.edit.PixelSize(300, 400), model.state.value.displaySize)
        assertEquals(EditCrop(0, 100, 300, 400), model.display)
        model.flipHorizontal()
        assertEquals(stored, model.recipe.crop)
        assertEquals(EditCrop(0, 100, 300, 400), model.display)
        model.flipVertical()
        assertEquals(EditCrop(0, 0, 300, 300), model.display)
        model.rotateLeft()
        model.rotateLeft()
        assertEquals(stored, model.recipe.crop)
        model.nudgeEdge(CropEdge.TOP, 1)
        model.commitCrop()
        val display = model.display
        assertEquals(EditGeometryCheck.toSource(display, model.recipe.orientation), model.recipe.crop)
    }

    @Test fun `aspect choices lock the ratio around the centre and follow a quarter turn`() {
        val model = opened()
        model.setAspect(EditorAspect.SQUARE)
        assertEquals(EditCrop(50, 0, 350, 300), model.display)
        model.setAspect(EditorAspect.R16_9)
        assertEquals(EditCrop(0, 0, 300, 169), model.display.let { EditCrop(0, 0, it.width, it.height) })
        model.setAspect(EditorAspect.ORIGINAL)
        assertEquals(300 to 225, model.display.width to model.display.height)
        model.reset()
        model.setAspect(EditorAspect.R4_3)
        assertEquals(EditCrop(0, 0, 400, 300), model.display)
        model.cropEdge(CropEdge.RIGHT, 200)
        model.commitCrop()
        assertEquals(EditCrop(0, 75, 200, 225), model.display)
        model.rotateRight()
        assertEquals(EditorAspect.R3_4, model.state.value.aspect)
        assertEquals(150, model.display.width)
        assertEquals(200, model.display.height)
        model.setAspect(EditorAspect.FREE)
        model.cropEdge(CropEdge.BOTTOM, 390)
        assertEquals(150, model.display.width)
        model.reset()
        assertEquals(EditorAspect.FREE, model.state.value.aspect)
    }

    @Test fun `edge sliders and nudges clamp to the image and the minimum size and move exactly one pixel`() {
        val model = opened()
        model.cropEdge(CropEdge.LEFT, -50)
        assertEquals(0, model.display.left)
        model.cropEdge(CropEdge.LEFT, 390)
        assertEquals(EditCrop(368, 0, 400, 300), model.display)
        model.cropEdge(CropEdge.LEFT, 120)
        model.commitCrop()
        model.nudgeEdge(CropEdge.LEFT, 1)
        assertEquals(121, model.display.left)
        model.nudgeEdge(CropEdge.LEFT, -1)
        model.nudgeEdge(CropEdge.LEFT, -1)
        assertEquals(119, model.display.left)
        model.nudgeEdge(CropEdge.RIGHT, 1)
        assertEquals(400, model.display.right)
        model.nudgeEdge(CropEdge.BOTTOM, -1)
        model.nudgeEdge(CropEdge.TOP, 1)
        assertEquals(EditCrop(119, 1, 400, 299), model.display)
        model.commitCrop()
        model.undo()
        assertEquals(EditCrop(120, 0, 400, 300), model.display)
        model.cropEdge(CropEdge.BOTTOM, 5000)
        assertEquals(300, model.display.bottom)
    }

    @Test fun `undo to a crop that no longer fits the locked aspect frees the aspect`() {
        val model = opened()
        model.cropEdge(CropEdge.LEFT, 150)
        model.commitCrop()
        model.setAspect(EditorAspect.SQUARE)
        model.undo()
        assertEquals(EditorAspect.FREE, model.state.value.aspect)
        assertEquals(EditCrop(150, 0, 400, 300), model.display)
    }

    @Test fun `a saved Light, Colour or Detail tab opens Adjust and its id is replaced`() {
        listOf("light", "colour", "detail").forEach { old ->
            val saved = SavedStateHandle(mapOf("editor.tool" to old))
            assertEquals(EditorTool.ADJUST, opened(saved).state.value.tool, old)
            assertEquals("adjust", saved.get<String>("editor.tool"), old)
        }
        assertEquals(EditorTool("markup"), opened(SavedStateHandle(mapOf("editor.tool" to "markup"))).state.value.tool)
        assertEquals(listOf("crop", "looks", "adjust", "markup", "hide"), photoTools.map { it.tool.id })
    }

    @Test fun `a part of Adjust is marked changed only by its own adjustments`() {
        val plain = EditRecipe(EditCrop(0, 0, 100, 100))
        assertEquals(emptyList<AdjustPart>(), AdjustPart.entries.filter { it.changed(plain) })
        assertEquals(listOf(AdjustPart.LIGHT), AdjustPart.entries.filter { it.changed(plain.copy(tone = ToneColor(shadows = 4))) })
        assertEquals(listOf(AdjustPart.COLOR), AdjustPart.entries.filter { it.changed(plain.copy(tone = ToneColor(tint = -1))) })
        assertEquals(listOf(AdjustPart.DETAIL), AdjustPart.entries.filter { it.changed(plain.copy(finish = EditFinish(vignette = -3))) })
        assertEquals(listOf(AdjustPart.DETAIL), AdjustPart.entries.filter { it.changed(plain.copy(detail = EditDetail(sharpness = 2))) })
    }

    @Test fun `recipe, tool, aspect and history survive process death`() {
        val saved = SavedStateHandle()
        val first = opened(saved)
        first.selectTool(EditorTool.ADJUST)
        first.setTone(ToneField.SHADOWS, 30); first.commitTone()
        first.cropEdge(CropEdge.TOP, 40); first.commitCrop()
        first.rotateRight()
        first.undo()
        val second = opened(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        assertEquals(first.recipe, second.recipe)
        assertEquals(EditorTool.ADJUST, second.state.value.tool)
        assertTrue(second.state.value.canUndo)
        assertTrue(second.state.value.canRedo)
        second.redo()
        assertEquals(EditOrientation(1), second.recipe.orientation)
        second.undo(); second.undo()
        assertEquals(EditCrop(0, 0, 400, 300), second.recipe.crop)
        assertEquals(30, second.recipe.tone.shadows)
        idle()
        assertEquals(30, engine.sessions.last().tones.last().shadows)
    }

    @Test fun `the whole undo history up to its limit survives process death and saved state holds only its place`() {
        val saved = SavedStateHandle()
        val first = opened(saved)
        (1..100).forEach { first.setTone(ToneField.TINT, it); first.commitTone() }
        (1..20).forEach { first.setTone(ToneField.WARMTH, it); first.commitTone() }
        first.undo()
        idle()
        assertEquals(setOf("editor.session", "editor.format", "editor.position", "editor.aspect"),
            saved.keys().filterNot { it.startsWith("editor.item.") }.toSet())
        assertEquals(119, saved.get<Int>("editor.position"))
        val second = opened(saved.copied())
        assertNull(second.state.value.message)
        assertEquals(first.recipe, second.recipe)
        assertTrue(second.state.value.canRedo)
        var undos = 0
        while (second.state.value.canUndo) { second.undo(); undos++ }
        assertEquals(99, undos)
        assertEquals(ToneColor(tint = 20), second.recipe.tone)
    }

    @Test fun `a history step only queues its write, which the session log then holds`() {
        val saved = SavedStateHandle()
        val model = opened(saved)
        model.setTone(ToneField.SHADOWS, 10); model.commitTone()
        idle()
        val log = File(models.sessionRoot, "${saved.get<String>("editor.session")}/history.log")
        val before = log.length()
        model.setTone(ToneField.SHADOWS, 20); model.commitTone()
        assertEquals(before, log.length())
        idle()
        assertTrue(log.length() > before)
    }

    @Test fun `saved edits that cannot be read back say so and open the photo unedited`() {
        val saved = SavedStateHandle()
        val first = opened(saved)
        first.setTone(ToneField.CONTRAST, 40); first.commitTone()
        first.cropEdge(CropEdge.TOP, 40); first.commitCrop()
        idle()
        val id = checkNotNull(saved.get<String>("editor.session"))
        val log = File(models.sessionRoot, "$id/history.log")
        val bytes = log.readBytes()
        val damaged = listOf<(SavedStateHandle) -> Unit>(
            { it["editor.position"] = 9 },
            { it["editor.format"] = 99 },
            { it.remove<Int>("editor.position") },
            { it["editor.session"] = "not-a-session" },
            { log.writeBytes(bytes.copyOf().also { b -> b[12] = (b[12] + 1).toByte() }) },
            { log.delete() },
        )
        damaged.forEach { damage ->
            checkNotNull(log.parentFile).mkdirs()
            log.writeBytes(bytes)
            val copy = saved.copied().also(damage)
            val restored = opened(copy)
            assertEquals(EditorMessage.EDITS_NOT_RESTORED, restored.state.value.message)
            assertEquals(EditRecipe(EditCrop(0, 0, 400, 300)), restored.recipe)
            assertFalse(restored.state.value.canUndo)
            assertNull(copy.get<String>("editor.session"))
            restored.messageShown()
            assertNull(restored.state.value.message)
        }
    }

    @Test fun `a torn last write is dropped, and the position it held is reported as not restored`() {
        val saved = SavedStateHandle()
        val first = opened(saved)
        first.setTone(ToneField.CONTRAST, 40); first.commitTone()
        first.setTone(ToneField.CONTRAST, 50); first.commitTone()
        idle()
        val log = File(models.sessionRoot, "${saved.get<String>("editor.session")}/history.log")
        java.io.RandomAccessFile(log, "rw").use { it.setLength(log.length() - 2) }
        val earlier = saved.copied().apply { set("editor.position", 1) }
        val restored = opened(earlier)
        assertNull(restored.state.value.message)
        assertEquals(40, restored.recipe.tone.contrast)
        assertFalse(restored.state.value.canRedo)
        java.io.RandomAccessFile(log, "rw").use { it.setLength(log.length() - 2) }
        val lost = opened(saved.copied())
        assertEquals(EditorMessage.EDITS_NOT_RESTORED, lost.state.value.message)
    }

    @Test fun `a large item is named only once it is stored, survives process death, and its loss is reported`() {
        val saved = SavedStateHandle()
        val first = opened(saved)
        var kept: ContentHash? = null
        first.keepContent(ByteArray(4096) { it.toByte() }) { kept = it }
        assertNull(kept)
        idle()
        val hash = checkNotNull(kept)
        val stroke = StrokeMark(1, false, hash, ImageRect(1f, 2f, 30f, 40f), 0.01f, -1)
        first.change { it.copy(marks = it.marks + stroke) }
        first.finishChange()
        idle()
        val second = opened(saved.copied())
        assertEquals(listOf<MarkItem>(stroke), second.recipe.marks)
        assertTrue(second.state.value.changed)
        File(models.sessionRoot, "${saved.get<String>("editor.session")}/items/${hash.hex}").delete()
        val third = opened(saved.copied())
        assertEquals(EditorMessage.EDITS_NOT_RESTORED, third.state.value.message)
        assertTrue(third.recipe.marks.isEmpty())
    }

    @Test fun `closing the editor discards its session, and a model cleared without closing keeps it`() {
        val saved = SavedStateHandle()
        val first = opened(saved)
        first.setTone(ToneField.CONTRAST, 40); first.commitTone()
        idle()
        val folder = File(models.sessionRoot, checkNotNull(saved.get<String>("editor.session")))
        models.clear()
        idle()
        assertTrue(folder.exists())
        val second = opened(saved.copied())
        assertEquals(40, second.recipe.tone.contrast)
        second.requestClose()
        second.confirmDiscard()
        models.clear()
        idle()
        assertFalse(folder.exists())
    }

    @Test fun `history steps compare list items by id and skip a change that changes nothing`() {
        val model = opened()
        val hash = ContentHash("a".repeat(64))
        val marks = (1L..500L).map { StrokeMark(it, false, hash, ImageRect(0f, 0f, 1f, 1f), 0.01f, -1) }
        model.change { it.copy(marks = marks) }
        model.finishChange()
        model.change { it.copy(marks = marks.toList()) }
        model.finishChange()
        model.undo()
        assertTrue(model.recipe.marks.isEmpty())
        model.redo()
        model.change { it.copy(marks = marks.dropLast(1) + marks.last().copy(width = 0.02f)) }
        model.finishChange()
        model.undo()
        assertEquals(marks, model.recipe.marks)
    }

    private fun SavedStateHandle.copied() = SavedStateHandle(keys().associateWith { get<Any>(it) })

    @Test fun `the saved item fields round trip and malformed ones are refused`() {
        val item = tile(42)
        val fields = item.editorFields()
        assertEquals(EditSubject.Library(item), editorItem { fields[it] })
        assertNull(editorItem { if (it == "width") -1 else fields[it] })
        assertNull(editorItem { if (it == "size") 3 else fields[it] })
        assertNull(editorItem { if (it == "key") byteArrayOf(9) else fields[it] })
        val restored = models.editor(engine, coordinator, SavedStateHandle(fields.mapKeys { "editor.item.${it.key}" }))
        assertEquals(EditSubject.Library(item), restored.state.value.item)
    }

    @Test fun `editable accepts the still formats the engine supports and nothing else`() {
        listOf("image/jpeg", "image/png", "image/webp", "image/heic", "image/heif", "image/avif", "IMAGE/JPEG").forEach {
            assertTrue(editable(tile(mime = it)), it)
        }
        listOf("image/gif", "image/bmp", "image/x-adobe-dng", "video/mp4").forEach { assertFalse(editable(tile(mime = it)), it) }
        assertFalse(editable(tile(mime = "image/jpeg", kind = MediaKind.VIDEO)))
    }

    @Test fun `close asks before discarding changes and Back closes the innermost surface first`() {
        val untouched = opened()
        untouched.back()
        assertEquals(EditorExit(null), untouched.state.value.exit)
        val model = opened()
        model.rotateRight()
        model.requestSave()
        model.back()
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        model.back()
        assertTrue(model.state.value.confirmingDiscard)
        model.back()
        assertFalse(model.state.value.confirmingDiscard)
        assertNull(model.state.value.exit)
        model.requestClose()
        model.confirmDiscard()
        assertEquals(EditorExit(null), model.state.value.exit)
    }

    @Test fun `allowing location access re-reads the source facts and keeps the edit`() {
        engine.source = source(warnings = setOf(com.mudlej.mjgallery.media.edit.EditWarning.LOCATION_NOT_READABLE))
        val model = opened()
        model.setTone(ToneField.WARMTH, 20); model.commitTone()
        engine.source = source()
        model.locationAccessChanged()
        idle()
        assertTrue(model.state.value.source!!.warnings.isEmpty())
        assertEquals(20, model.recipe.tone.warmth)
        assertTrue(model.state.value.canUndo)
        assertTrue(engine.sessions.first().closed)
        assertSame(engine.sessions.last().rendered, model.preview.value?.bitmap)
    }

    @Test fun `clearing the model closes the session`() {
        opened()
        models.clear()
        assertTrue(engine.sessions.single().closed)
    }

    @Test fun `replacing the session closes the old one even when the first render fails`() {
        val model = opened()
        val first = engine.sessions.single()
        engine.renderFailure = IllegalStateException("preview failed")
        model.locationAccessChanged()
        idle()
        assertEquals(EditorMessage.PREVIEW_FAILED, model.state.value.message)
        assertNull(model.preview.value)
        assertTrue(first.closed)
    }

    @Test fun `when history is not restored the saved aspect is reset with the crop`() {
        val saved = SavedStateHandle()
        val first = opened(saved)
        first.setAspect(EditorAspect.SQUARE)
        first.setTone(ToneField.CONTRAST, 40)
        first.commitTone()
        idle()
        val id = checkNotNull(saved.get<String>("editor.session"))
        File(models.sessionRoot, "$id/history.log").delete()
        val copy = saved.copied()
        val restored = opened(copy)
        assertEquals(EditorMessage.EDITS_NOT_RESTORED, restored.state.value.message)
        assertEquals(EditorAspect.FREE, restored.state.value.aspect)
        assertEquals(EditorAspect.FREE.name, copy.get<String>("editor.aspect"))
        assertEquals(EditRecipe(EditCrop(0, 0, 400, 300)), restored.recipe)
    }

    @Test fun `the aspect choice is part of each history entry and of the saved history`() {
        val saved = SavedStateHandle()
        val model = opened(saved)
        model.setAspect(EditorAspect.SQUARE)
        model.setAspect(EditorAspect.FREE)
        model.cropEdge(CropEdge.LEFT, 80); model.commitCrop()
        model.undo()
        assertEquals(EditorAspect.FREE, model.state.value.aspect)
        model.undo()
        assertEquals(EditorAspect.SQUARE, model.state.value.aspect)
        assertEquals(EditCrop(50, 0, 350, 300), model.display)
        val restored = opened(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        assertEquals(EditorAspect.SQUARE, restored.state.value.aspect)
        restored.undo()
        assertEquals(EditorAspect.FREE, restored.state.value.aspect)
        assertEquals(EditCrop(0, 0, 400, 300), restored.display)
        restored.redo(); restored.redo()
        assertEquals(EditorAspect.FREE, restored.state.value.aspect)
    }
}


private object EditGeometryCheck {
    fun toSource(display: EditCrop, orientation: EditOrientation) =
        com.mudlej.mjgallery.media.edit.EditGeometry.toSource(display, 400, 300, orientation)
}
