package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.media.edit.ContentHash
import com.mudlej.mjgallery.media.edit.EditStateFormat
import com.mudlej.mjgallery.media.edit.session.EditSessionRead
import com.mudlej.mjgallery.media.edit.session.EditSessionStore
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

internal class EditSession<E : Any>(
    private val saved: SavedStateHandle,
    private val store: EditSessionStore?,
    private val encode: (E) -> ByteArray,
    private val same: (E, E) -> Boolean = { a, b -> a == b },
    private val references: (E) -> Set<ContentHash> = { emptySet() },
) {
    private var id: String? = saved.get<String>(SESSION)?.also { store?.resume(it) }
    var history: SessionHistory<E>? = null
        private set

    suspend fun open(initial: E, decode: (ByteArray) -> E?): Boolean {
        if (history != null) return true
        val previous = id
        val restored = previous?.let { restore(it, decode) }
        history = restored ?: SessionHistory(initial, same)
        if (previous != null && restored == null) forget(previous)
        store?.sweep()
        return previous == null || restored != null
    }

    fun commit(entry: E): Boolean {
        val history = history ?: return false
        if (!history.commit(entry)) return false
        val known = id
        if (known == null) begin() else store?.append(known, history.position) { encode(entry) }
        saved[POSITION] = history.position
        return true
    }

    fun undo(): E? = travel { it.undo() }

    fun redo(): E? = travel { it.redo() }

    suspend fun keep(bytes: ByteArray): ContentHash? {
        val store = store ?: return null
        if (history == null) return null
        return store.put(id ?: begin() ?: return null, bytes)
    }

    suspend fun content(hash: ContentHash): ByteArray? = try {
        store?.content(id ?: return null, hash)
    } catch (_: IOException) {
        null
    }

    fun close(discard: Boolean) {
        val known = id
        if (known != null) store?.end(known, discard) else store?.sweep()
    }

    private fun travel(step: (SessionHistory<E>) -> E?): E? {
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
        history.entries().forEach { (position, entry) -> store.append(started, position) { encode(entry) } }
        return started
    }

    private suspend fun restore(id: String, decode: (ByteArray) -> E?): SessionHistory<E>? {
        val store = store ?: return null
        if (saved.get<Int>(FORMAT) != EditStateFormat.VERSION) return null
        val position = saved.get<Int>(POSITION) ?: return null
        return try {
            val read = store.read(id, decode) as? EditSessionRead.Restored ?: return null
            val history = SessionHistory.restore(read.entries, position, same) ?: return null
            val needed = read.entries.flatMapTo(HashSet()) { references(it.second) }
            if (needed.isNotEmpty() && store.missing(id, needed).isNotEmpty()) return null
            history
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            null
        }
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
