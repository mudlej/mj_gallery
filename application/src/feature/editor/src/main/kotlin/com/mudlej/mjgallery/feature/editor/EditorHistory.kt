package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.media.edit.EditRecipe

internal const val HISTORY_LIMIT = 100
internal const val SAVED_HISTORY_LIMIT = 30

internal data class EditorEntry(val recipe: EditRecipe, val aspect: EditorAspect = EditorAspect.FREE)

internal typealias EditorHistory = UndoHistory<EditorEntry>

internal class UndoHistory<T>(
    committed: T,
    undo: List<T> = emptyList(),
    redo: List<T> = emptyList(),
) {
    var committed: T = committed
        private set
    private val undo = ArrayDeque(undo)
    private val redo = ArrayDeque(redo)

    val canUndo: Boolean get() = undo.isNotEmpty()
    val canRedo: Boolean get() = redo.isNotEmpty()
    val undoEntries: List<T> get() = undo.toList()
    val redoEntries: List<T> get() = redo.toList()

    fun commit(entry: T): Boolean {
        if (entry == committed) return false
        undo.addLast(committed)
        while (undo.size > HISTORY_LIMIT) undo.removeFirst()
        redo.clear()
        committed = entry
        return true
    }

    fun undo(): T? {
        val previous = undo.removeLastOrNull() ?: return null
        redo.addLast(committed)
        committed = previous
        return previous
    }

    fun redo(): T? {
        val next = redo.removeLastOrNull() ?: return null
        undo.addLast(committed)
        committed = next
        return next
    }
}
