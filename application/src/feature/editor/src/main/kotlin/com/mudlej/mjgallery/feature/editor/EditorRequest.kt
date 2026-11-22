package com.mudlej.mjgallery.feature.editor

import android.os.Bundle
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.EditCommitMode

data class EditorResult(val mode: EditCommitMode, val key: MediaKey?, val originalRemoved: Boolean = false)

private val EDITABLE_IMAGE_TYPES = setOf(
    "image/jpeg", "image/png", "image/webp", "image/heic", "image/heif", "image/avif",
)

fun editable(item: MediaTile): Boolean = editable(EditSubject.Library(item))

fun editable(subject: EditSubject): Boolean = when (subject.kind) {
    MediaKind.IMAGE -> subject.mimeType.lowercase() in EDITABLE_IMAGE_TYPES
    MediaKind.VIDEO -> subject.mimeType.lowercase().startsWith("video/")
}

fun MediaTile.toEditorBundle(): Bundle = EditSubject.Library(this).toEditorBundle()

fun EditSubject.toEditorBundle(): Bundle = Bundle().apply {
    editorFields().forEach { (name, value) ->
        when (value) {
            is Int -> putInt(name, value)
            is Long -> putLong(name, value)
            is String -> putString(name, value)
            is ByteArray -> putByteArray(name, value)
        }
    }
}

fun Bundle.toEditorItem(): EditSubject? = editorItem { rawValue(it) }

fun EditorResult.toBundle(): Bundle = Bundle().apply {
    putString("mode", mode.name)
    putBoolean("originalRemoved", originalRemoved)
    key?.let { putByteArray("key", MediaKeyCodec().encode(it)) }
}

fun Bundle.toEditorResult(): EditorResult? {
    val mode = EditCommitMode.entries.firstOrNull { it.name == getString("mode") } ?: return null
    val key = if (containsKey("key")) getByteArray("key")?.let { MediaKeyCodec().decode(it).getOrNull() } ?: return null
        else null
    return EditorResult(mode, key, getBoolean("originalRemoved"))
}

internal fun MediaTile.editorFields(): Map<String, Any> = EditSubject.Library(this).editorFields()

internal fun EditSubject.editorFields(): Map<String, Any> = when (this) {
    is EditSubject.Library -> mapOf(
        "key" to MediaKeyCodec().encode(tile.key),
        "name" to tile.displayName,
        "mime" to tile.mimeType,
        "width" to tile.width,
        "height" to tile.height,
        "duration" to tile.durationMillis,
        "instant" to tile.timelineInstant,
        "added" to tile.dateAdded,
        "generation" to tile.generationModified,
        "size" to tile.size,
    )
    is EditSubject.Imported -> mapOf(
        "origin" to IMPORTED,
        "path" to path,
        "name" to displayName,
        "kind" to kind.name,
        "mime" to mimeType,
        "size" to size,
        "modified" to modifiedMillis,
        "captured" to (capturedAtMillis ?: -1L),
    )
}

internal fun editorItem(read: (String) -> Any?): EditSubject? {
    if (read("origin") == IMPORTED) return importedItem(read)
    val key = (read("key") as? ByteArray)?.let { MediaKeyCodec().decode(it).getOrNull() } ?: return null
    val name = read("name") as? String ?: return null
    val mime = read("mime") as? String ?: return null
    val width = read("width") as? Int ?: return null
    val height = read("height") as? Int ?: return null
    val longs = listOf("duration", "instant", "added", "generation", "size").map { read(it) as? Long ?: return null }
    if (width < 0 || height < 0 || longs.any { it < 0 }) return null
    return EditSubject.Library(MediaTile(key, name, mime, width, height, longs[0], longs[1], longs[2], longs[3], longs[4]))
}

private fun importedItem(read: (String) -> Any?): EditSubject.Imported? {
    val path = read("path") as? String ?: return null
    val name = read("name") as? String ?: return null
    val kind = MediaKind.entries.firstOrNull { it.name == read("kind") } ?: return null
    val mime = read("mime") as? String ?: return null
    val size = read("size") as? Long ?: return null
    val modified = read("modified") as? Long ?: return null
    val captured = read("captured") as? Long ?: return null
    if (size < 0 || modified < 0 || path.isEmpty() || name.isEmpty()) return null
    return EditSubject.Imported(path, name, kind, mime, size, modified, captured.takeIf { it >= 0 })
}

private const val IMPORTED = "imported"

@Suppress("DEPRECATION")
private fun Bundle.rawValue(key: String): Any? = get(key)
