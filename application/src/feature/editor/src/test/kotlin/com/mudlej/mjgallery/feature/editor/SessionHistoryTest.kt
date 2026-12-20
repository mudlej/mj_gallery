package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.media.edit.ContentHash
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.ImagePoint
import com.mudlej.mjgallery.media.edit.ImageRect
import com.mudlej.mjgallery.media.edit.LineMark
import com.mudlej.mjgallery.media.edit.StrokeMark
import com.mudlej.mjgallery.media.edit.ToneColor
import com.mudlej.mjgallery.media.edit.session.EDIT_SESSION_HISTORY_LIMIT
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SessionHistoryTest {
    private fun entry(tint: Int) = EditorEntry(EditRecipe(EditCrop(0, 0, 10, 10), tone = ToneColor(tint = tint)))

    @Test fun `random commits, undos and redos behave as the old history did, and the log replay gives the same line`() {
        val random = Random(9)
        repeat(20) {
            val old = ReferenceHistory(entry(0))
            val new = SessionHistory(entry(0), EditorEntry::sameAs)
            val log = mutableListOf<Pair<Int, EditorEntry>>(0 to entry(0))
            repeat(600) {
                when (random.nextInt(10)) {
                    in 0..5 -> {
                        val next = entry(random.nextInt(-3, 4))
                        val committed = new.commit(next)
                        assertEquals(old.commit(next), committed)
                        if (committed) log += new.position to next
                    }
                    in 6..7 -> assertEquals(old.undo(), new.undo())
                    else -> assertEquals(old.redo(), new.redo())
                }
                assertEquals(old.committed, new.committed)
                assertEquals(old.canUndo, new.canUndo)
                assertEquals(old.canRedo, new.canRedo)
            }
            val replayed = com.mudlej.mjgallery.media.edit.session.HistoryLine<EditorEntry>(EDIT_SESSION_HISTORY_LIMIT)
            log.forEach { (position, value) -> assertTrue(replayed.append(position, value)) }
            assertEquals(new.entries(), replayed.entries())
            val restored = checkNotNull(SessionHistory.restore(replayed.entries(), new.position))
            assertEquals(new.committed, restored.committed)
            assertEquals(new.canUndo, restored.canUndo)
            assertEquals(new.canRedo, restored.canRedo)
        }
    }

    @Test fun `a restore needs its position on a whole line`() {
        val entries = (3..6).map { it to entry(it) }
        assertNull(SessionHistory.restore(entries, 2))
        assertNull(SessionHistory.restore(entries, 7))
        assertNull(SessionHistory.restore(entries.filter { it.first != 5 }, 4))
        assertEquals(entry(5), SessionHistory.restore(entries, 5)?.committed)
    }

    @Test fun `entries are the same when their items match by id and content, in order`() {
        val hash = ContentHash("b".repeat(64))
        val a = StrokeMark(1, false, hash, ImageRect(0f, 0f, 1f, 1f), 0.1f, 0)
        val b = LineMark(2, true, ImagePoint(0f, 0f), ImagePoint(1f, 1f), 0.1f, 0)
        val base = EditRecipe(EditCrop(0, 0, 10, 10))
        fun with(vararg marks: com.mudlej.mjgallery.media.edit.MarkItem) = EditorEntry(base.copy(marks = marks.toList()))
        assertTrue(with(a, b).sameAs(with(a.copy(), b.copy())))
        assertFalse(with(a, b).sameAs(with(b, a)))
        assertFalse(with(a, b).sameAs(with(a, b.copy(id = 3))))
        assertFalse(with(a, b).sameAs(with(a, b.copy(arrow = false))))
        assertFalse(with(a).sameAs(with(a, b)))
        assertFalse(with(a).sameAs(EditorEntry(base.copy(marks = listOf(a)), EditorAspect.SQUARE)))
        assertFalse(with(a).sameAs(EditorEntry(base.copy(marks = listOf(a), tone = ToneColor(tint = 1)))))
    }

    @Test fun `an entry round trips through its saved form, and one that does not fit the photo is refused`() {
        val saved = EditorEntry(EditRecipe(EditCrop(1, 2, 9, 8), tone = ToneColor(tint = 5)), EditorAspect.R16_9)
        assertEquals(saved, EditorEntryFormat.decode(EditorEntryFormat.encode(saved), 10, 10))
        assertEquals(entry(3), EditorEntryFormat.decode(EditorEntryFormat.encode(entry(3)), 10, 10))
        assertNull(EditorEntryFormat.decode(EditorEntryFormat.encode(saved), 8, 10))
        val unknownAspect = com.mudlej.mjgallery.media.edit.EditStateFormat.encode(saved.recipe) {
            section(com.mudlej.mjgallery.media.edit.EditStateTags.EDITOR_FIRST) { string("R5_4") }
        }
        assertNull(EditorEntryFormat.decode(unknownAspect, 10, 10))
        val video = EditorEntry(EditRecipe(EditCrop(0, 0, 10, 10), video = com.mudlej.mjgallery.media.edit.VideoEdit(0, 1000)))
        assertNull(EditorEntryFormat.decode(EditorEntryFormat.encode(video), 10, 10))
    }
}

private class ReferenceHistory<T>(var committed: T) {
    private val undo = ArrayDeque<T>()
    private val redo = ArrayDeque<T>()
    val canUndo: Boolean get() = undo.isNotEmpty()
    val canRedo: Boolean get() = redo.isNotEmpty()

    fun commit(entry: T): Boolean {
        if (entry == committed) return false
        undo.addLast(committed)
        while (undo.size > EDIT_SESSION_HISTORY_LIMIT) undo.removeFirst()
        redo.clear()
        committed = entry
        return true
    }

    fun undo(): T? = undo.removeLastOrNull()?.also { redo.addLast(committed); committed = it }

    fun redo(): T? = redo.removeLastOrNull()?.also { undo.addLast(committed); committed = it }
}
