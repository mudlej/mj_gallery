package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditStateFormat
import com.mudlej.mjgallery.media.edit.EditStateRecord
import com.mudlej.mjgallery.media.edit.EditStateTags
import com.mudlej.mjgallery.media.edit.session.EDIT_SESSION_HISTORY_LIMIT
import com.mudlej.mjgallery.media.edit.session.HistoryLine

internal data class EditorEntry(val recipe: EditRecipe, val aspect: EditorAspect = EditorAspect.FREE)

internal class SessionHistory<E : Any> private constructor(
    private val line: HistoryLine<E>,
    position: Int,
    private val same: (E, E) -> Boolean,
) {
    constructor(initial: E, same: (E, E) -> Boolean = { a, b -> a == b }) :
        this(HistoryLine<E>(EDIT_SESSION_HISTORY_LIMIT).apply { append(0, initial) }, 0, same)

    var position: Int = position
        private set

    val committed: E get() = checkNotNull(line[position])
    val canUndo: Boolean get() = line.contains(position - 1)
    val canRedo: Boolean get() = line.contains(position + 1)

    fun entries(): List<Pair<Int, E>> = line.entries()

    fun commit(entry: E): Boolean {
        if (same(entry, committed)) return false
        line.append(position + 1, entry)
        position++
        return true
    }

    fun undo(): E? = line[position - 1]?.also { position-- }

    fun redo(): E? = line[position + 1]?.also { position++ }

    companion object {
        fun <E : Any> restore(entries: List<Pair<Int, E>>, position: Int, same: (E, E) -> Boolean = { a, b -> a == b }): SessionHistory<E>? {
            val line = HistoryLine<E>(EDIT_SESSION_HISTORY_LIMIT)
            if (entries.any { (at, entry) -> !line.append(at, entry) } || line.size != entries.size || !line.contains(position)) return null
            return SessionHistory(line, position, same)
        }
    }
}

internal fun EditorEntry.sameAs(other: EditorEntry): Boolean = this === other || aspect == other.aspect && recipe.sameAs(other.recipe)

internal fun EditRecipe.sameAs(other: EditRecipe): Boolean = this === other ||
    sameItems(hides, other.hides) { it.id } && sameItems(marks, other.marks) { it.id } && sameItems(patches, other.patches) { it.id } &&
    copy(hides = emptyList(), marks = emptyList(), patches = emptyList()) ==
    other.copy(hides = emptyList(), marks = emptyList(), patches = emptyList())

private inline fun <T> sameItems(a: List<T>, b: List<T>, id: (T) -> Long): Boolean =
    a === b || a.size == b.size && a.indices.all { id(a[it]) == id(b[it]) } && a.indices.all { a[it] === b[it] || a[it] == b[it] }

internal object EditorEntryFormat {
    const val ASPECT = EditStateTags.EDITOR_FIRST

    fun encode(entry: EditorEntry): ByteArray = EditStateFormat.encode(entry.recipe) {
        if (entry.aspect != EditorAspect.FREE) section(ASPECT) { string(entry.aspect.name) }
    }

    fun decode(bytes: ByteArray, width: Int, height: Int): EditorEntry? {
        val record = EditStateFormat.decode(bytes) ?: return null
        val aspect = aspect(record) ?: return null
        if (record.recipe.video != null || !record.recipe.crop.fits(width, height)) return null
        return EditorEntry(record.recipe, aspect)
    }

    fun aspect(record: EditStateRecord): EditorAspect? = try {
        record.section(ASPECT) { string() }?.let { name -> EditorAspect.entries.firstOrNull { it.name == name } ?: return null }
            ?: EditorAspect.FREE
    } catch (_: Exception) {
        null
    }
}

internal fun EditCrop.fits(width: Int, height: Int): Boolean =
    left >= 0 && top >= 0 && right <= width && bottom <= height && this.width > 0 && this.height > 0
