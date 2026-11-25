package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditStateFormat
import com.mudlej.mjgallery.media.edit.EditStateTags
import com.mudlej.mjgallery.media.edit.session.HistoryLine

internal class SessionHistory private constructor(private val line: HistoryLine<EditorEntry>, position: Int) {
    constructor(initial: EditorEntry) : this(HistoryLine<EditorEntry>(HISTORY_LIMIT).apply { append(0, initial) }, 0)

    var position: Int = position
        private set

    val committed: EditorEntry get() = checkNotNull(line[position])
    val canUndo: Boolean get() = line.contains(position - 1)
    val canRedo: Boolean get() = line.contains(position + 1)

    fun entries(): List<Pair<Int, EditorEntry>> = line.entries()

    fun commit(entry: EditorEntry): Boolean {
        if (entry.sameAs(committed)) return false
        line.append(position + 1, entry)
        position++
        return true
    }

    fun undo(): EditorEntry? = line[position - 1]?.also { position-- }

    fun redo(): EditorEntry? = line[position + 1]?.also { position++ }

    companion object {
        fun restore(entries: List<Pair<Int, EditorEntry>>, position: Int): SessionHistory? {
            val line = HistoryLine<EditorEntry>(HISTORY_LIMIT)
            if (entries.any { (at, entry) -> !line.append(at, entry) } || line.size != entries.size || !line.contains(position)) return null
            return SessionHistory(line, position)
        }
    }
}

internal fun EditorEntry.sameAs(other: EditorEntry): Boolean = this === other || aspect == other.aspect && recipe.sameAs(other.recipe)

private fun EditRecipe.sameAs(other: EditRecipe): Boolean = this === other ||
    sameItems(hides, other.hides) { it.id } && sameItems(marks, other.marks) { it.id } && sameItems(patches, other.patches) { it.id } &&
    copy(hides = emptyList(), marks = emptyList(), patches = emptyList()) ==
    other.copy(hides = emptyList(), marks = emptyList(), patches = emptyList())

private inline fun <T> sameItems(a: List<T>, b: List<T>, id: (T) -> Long): Boolean =
    a === b || a.size == b.size && a.indices.all { id(a[it]) == id(b[it]) } && a.indices.all { a[it] === b[it] || a[it] == b[it] }

internal object EditorEntryFormat {
    private const val ASPECT = EditStateTags.EDITOR_FIRST

    fun encode(entry: EditorEntry): ByteArray = EditStateFormat.encode(entry.recipe) {
        if (entry.aspect != EditorAspect.FREE) section(ASPECT) { string(entry.aspect.name) }
    }

    fun decode(bytes: ByteArray, width: Int, height: Int): EditorEntry? {
        val record = EditStateFormat.decode(bytes) ?: return null
        val aspect = try {
            record.section(ASPECT) { string() }?.let { name -> EditorAspect.entries.firstOrNull { it.name == name } ?: return null }
        } catch (_: Exception) {
            return null
        } ?: EditorAspect.FREE
        val crop = record.recipe.crop
        if (crop.left < 0 || crop.top < 0 || crop.right > width || crop.bottom > height || crop.width <= 0 || crop.height <= 0) return null
        return EditorEntry(record.recipe, aspect)
    }
}
