package com.mudlej.mjgallery.feature.editor

import android.os.Bundle
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.media.edit.EDITABLE_VIDEO_MIME_TYPES

data class EditorResult(val mode: EditCommitMode, val key: MediaKey?, val originalRemoved: Boolean = false)

private val EDITABLE_IMAGE_TYPES = setOf(
    "image/jpeg", "image/png", "image/webp", "image/heic", "image/heif", "image/avif",
)

fun editable(item: MediaTile): Boolean = when (item.key.kind) {
    MediaKind.IMAGE -> item.mimeType.lowercase() in EDITABLE_IMAGE_TYPES
    MediaKind.VIDEO -> item.mimeType.lowercase() in EDITABLE_VIDEO_MIME_TYPES
}

fun MediaTile.toEditorBundle(): Bundle = Bundle().apply {
    editorFields().forEach { (name, value) ->
        when (value) {
            is Int -> putInt(name, value)
            is Long -> putLong(name, value)
            is String -> putString(name, value)
            is ByteArray -> putByteArray(name, value)
        }
    }
}

fun Bundle.toEditorItem(): MediaTile? = editorItem { rawValue(it) }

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

internal fun MediaTile.editorFields(): Map<String, Any> = mapOf(
    "key" to MediaKeyCodec().encode(key),
    "name" to displayName,
    "mime" to mimeType,
    "width" to width,
    "height" to height,
    "duration" to durationMillis,
    "instant" to timelineInstant,
    "added" to dateAdded,
    "generation" to generationModified,
    "size" to size,
)

internal fun editorItem(read: (String) -> Any?): MediaTile? {
    val key = (read("key") as? ByteArray)?.let { MediaKeyCodec().decode(it).getOrNull() } ?: return null
    val name = read("name") as? String ?: return null
    val mime = read("mime") as? String ?: return null
    val width = read("width") as? Int ?: return null
    val height = read("height") as? Int ?: return null
    val longs = listOf("duration", "instant", "added", "generation", "size").map { read(it) as? Long ?: return null }
    if (width < 0 || height < 0 || longs.any { it < 0 }) return null
    return MediaTile(key, name, mime, width, height, longs[0], longs[1], longs[2], longs[3], longs[4])
}

@Suppress("DEPRECATION")
private fun Bundle.rawValue(key: String): Any? = get(key)
