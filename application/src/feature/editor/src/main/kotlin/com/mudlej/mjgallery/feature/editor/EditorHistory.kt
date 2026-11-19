package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.ToneColor

internal const val HISTORY_LIMIT = 100
internal const val SAVED_HISTORY_LIMIT = 30

internal data class EditorEntry(val recipe: EditRecipe, val aspect: EditorAspect = EditorAspect.FREE)

internal class EditorHistory(
    committed: EditorEntry,
    undo: List<EditorEntry> = emptyList(),
    redo: List<EditorEntry> = emptyList(),
) {
    var committed: EditorEntry = committed
        private set
    private val undo = ArrayDeque(undo)
    private val redo = ArrayDeque(redo)

    val canUndo: Boolean get() = undo.isNotEmpty()
    val canRedo: Boolean get() = redo.isNotEmpty()
    val undoEntries: List<EditorEntry> get() = undo.toList()
    val redoEntries: List<EditorEntry> get() = redo.toList()

    fun commit(entry: EditorEntry): Boolean {
        if (entry == committed) return false
        undo.addLast(committed)
        while (undo.size > HISTORY_LIMIT) undo.removeFirst()
        redo.clear()
        committed = entry
        return true
    }

    fun undo(): EditorEntry? {
        val previous = undo.removeLastOrNull() ?: return null
        redo.addLast(committed)
        committed = previous
        return previous
    }

    fun redo(): EditorEntry? {
        val next = redo.removeLastOrNull() ?: return null
        undo.addLast(committed)
        committed = next
        return next
    }
}

private const val RECIPE_INTS = 17

internal fun EditorEntry.toInts(): IntArray = with(recipe) {
    intArrayOf(
        crop.left, crop.top, crop.right, crop.bottom, orientation.quarterTurns, if (orientation.mirrored) 1 else 0,
        tone.exposure, tone.brightness, tone.contrast, tone.highlights, tone.shadows, tone.blackPoint,
        tone.saturation, tone.vibrance, tone.warmth, tone.tint, aspect.ordinal,
    )
}

internal fun List<EditorEntry>.toInts(): IntArray = IntArray(size * RECIPE_INTS).also { out ->
    forEachIndexed { index, entry -> entry.toInts().copyInto(out, index * RECIPE_INTS) }
}

internal fun IntArray.toRecipes(width: Int, height: Int): List<EditorEntry>? {
    if (size % RECIPE_INTS != 0) return null
    return (0 until size / RECIPE_INTS).map { index ->
        copyOfRange(index * RECIPE_INTS, (index + 1) * RECIPE_INTS).toRecipe(width, height) ?: return null
    }
}

internal fun IntArray.toRecipe(width: Int, height: Int): EditorEntry? {
    if (size != RECIPE_INTS) return null
    val crop = EditCrop(this[0], this[1], this[2], this[3])
    if (crop.left < 0 || crop.top < 0 || crop.right > width || crop.bottom > height || crop.width <= 0 || crop.height <= 0) return null
    if (this[4] !in 0..3 || this[5] !in 0..1) return null
    if ((6 until RECIPE_INTS - 1).any { this[it] !in -100..100 }) return null
    val aspect = EditorAspect.entries.getOrNull(this[16]) ?: return null
    return EditorEntry(EditRecipe(crop, EditOrientation(this[4], this[5] == 1), ToneColor(
        this[6], this[7], this[8], this[9], this[10], this[11], this[12], this[13], this[14], this[15],
    )), aspect)
}
