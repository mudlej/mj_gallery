package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.media.edit.ContentHash
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditStateFormat
import com.mudlej.mjgallery.media.edit.contentReferences
import com.mudlej.mjgallery.media.edit.session.EditSessionRead
import com.mudlej.mjgallery.media.edit.session.EditSessionStore

internal class PhotoEditSession(private val saved: SavedStateHandle, private val store: EditSessionStore?) {
    private var id: String? = saved.get<String>(SESSION)?.also { store?.resume(it) }
    var history: SessionHistory? = null
        private set

    suspend fun open(width: Int, height: Int): Boolean {
        if (history != null) return true
        val previous = id
        val restored = previous?.let { restore(it, width, height) }
        history = restored ?: SessionHistory(EditorEntry(EditRecipe(EditCrop(0, 0, width, height))))
        if (previous != null && restored == null) forget(previous)
        store?.sweep()
        return previous == null || restored != null
    }

    fun commit(entry: EditorEntry): Boolean {
        val history = history ?: return false
        if (!history.commit(entry)) return false
        val known = id
        if (known == null) begin() else store?.append(known, history.position) { EditorEntryFormat.encode(entry) }
        saved[POSITION] = history.position
        return true
    }

    fun undo(): EditorEntry? = travel { it.undo() }

    fun redo(): EditorEntry? = travel { it.redo() }

    suspend fun keep(bytes: ByteArray): ContentHash? {
        val store = store ?: return null
        if (history == null) return null
        return store.put(id ?: begin() ?: return null, bytes)
    }

    fun close(discard: Boolean) {
        val known = id
        if (known != null) store?.end(known, discard) else store?.sweep()
    }

    private fun travel(step: (SessionHistory) -> EditorEntry?): EditorEntry? {
        val history = history ?: return null
        val entry = step(history) ?: return null
        if (id != null) saved[POSITION] = history.position
        return entry
    }

    private fun begin(): String? {
        val store = store ?: return null
        val history = history ?: return null
        val started = store.start()
        id = started
        saved[SESSION] = started
        saved[FORMAT] = EditStateFormat.VERSION
        saved[POSITION] = history.position
        history.entries().forEach { (position, entry) -> store.append(started, position) { EditorEntryFormat.encode(entry) } }
        return started
    }

    private suspend fun restore(id: String, width: Int, height: Int): SessionHistory? {
        val store = store ?: return null
        if (saved.get<Int>(FORMAT) != EditStateFormat.VERSION) return null
        val position = saved.get<Int>(POSITION) ?: return null
        val read = store.read(id) { EditorEntryFormat.decode(it, width, height) } as? EditSessionRead.Restored ?: return null
        val history = SessionHistory.restore(read.entries, position) ?: return null
        val references = read.entries.flatMapTo(HashSet()) { it.second.recipe.contentReferences }
        if (references.isNotEmpty() && store.missing(id, references).isNotEmpty()) return null
        return history
    }

    private fun forget(old: String) {
        store?.end(old, discard = true)
        id = null
        saved.remove<String>(SESSION)
        saved.remove<Int>(FORMAT)
        saved.remove<Int>(POSITION)
    }

    companion object {
        const val SESSION = "editor.session"
        const val FORMAT = "editor.format"
        const val POSITION = "editor.position"
    }
}
