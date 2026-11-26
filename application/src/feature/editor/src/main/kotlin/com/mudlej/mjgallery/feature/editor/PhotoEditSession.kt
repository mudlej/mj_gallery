package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.media.edit.ContentHash
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.contentReferences
import com.mudlej.mjgallery.media.edit.session.EditSessionStore

internal class PhotoEditSession(saved: SavedStateHandle, store: EditSessionStore?) {
    private val session = EditSession(saved, store, EditorEntryFormat::encode, EditorEntry::sameAs) { it.recipe.contentReferences }
    val history: SessionHistory<EditorEntry>? get() = session.history

    suspend fun open(width: Int, height: Int): Boolean =
        session.open(EditorEntry(EditRecipe(EditCrop(0, 0, width, height)))) { EditorEntryFormat.decode(it, width, height) }

    fun commit(entry: EditorEntry): Boolean = session.commit(entry)

    fun undo(): EditorEntry? = session.undo()

    fun redo(): EditorEntry? = session.redo()

    suspend fun keep(bytes: ByteArray): ContentHash? = session.keep(bytes)

    suspend fun content(hash: ContentHash): ByteArray? = session.content(hash)

    fun close(discard: Boolean) = session.close(discard)
}
