package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.VIDEO_FULL_VOLUME
import com.mudlej.mjgallery.media.edit.VIDEO_MAX_PARTS
import com.mudlej.mjgallery.media.edit.VIDEO_MAX_VOLUME
import com.mudlej.mjgallery.media.edit.VideoEdit
import com.mudlej.mjgallery.media.edit.VideoRange
import com.mudlej.mjgallery.media.edit.VideoSource
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer

internal object VideoEditorSaved {
    private const val CROP = 1
    private const val ORIENTATION = 2
    private const val PARTS = 3
    private const val AUDIO = 4
    private const val ASPECT = 5

    fun write(entries: List<EditorEntry>): ByteArray = SavedSections.write(entries.map(::sections))

    fun write(entry: EditorEntry): ByteArray = write(listOf(entry))

    fun read(bytes: ByteArray, source: VideoSource): List<EditorEntry>? =
        SavedSections.read(bytes)?.map { entry(it, source) ?: return null }

    fun readOne(bytes: ByteArray, source: VideoSource): EditorEntry? = read(bytes, source)?.singleOrNull()

    private fun sections(entry: EditorEntry): Map<Int, ByteArray> {
        val recipe = entry.recipe
        val video = checkNotNull(recipe.video)
        val crop = recipe.crop
        return mapOf(
            CROP to ByteBuffer.allocate(16).putInt(crop.left).putInt(crop.top).putInt(crop.right).putInt(crop.bottom).array(),
            ORIENTATION to byteArrayOf(recipe.orientation.quarterTurns.toByte(), if (recipe.orientation.mirrored) 1 else 0),
            PARTS to ByteBuffer.allocate(2 + 16 * video.parts.size).apply {
                putShort(video.parts.size.toShort())
                video.parts.forEach { putLong(it.startMs); putLong(it.endMs) }
            }.array(),
            AUDIO to ByteBuffer.allocate(3).put(if (video.muted) 1 else 0).putShort(video.volume.toShort()).array(),
            ASPECT to byteArrayOf(entry.aspect.ordinal.toByte()),
        )
    }

    private fun entry(sections: Map<Int, ByteArray>, source: VideoSource): EditorEntry? = try {
        val crop = sections[CROP]?.takeIf { it.size == 16 }?.let { ByteBuffer.wrap(it) }?.let { EditCrop(it.int, it.int, it.int, it.int) }
        val parts = sections[PARTS]?.let { ByteBuffer.wrap(it) }?.let { buffer ->
            val count = buffer.short.toInt()
            if (count !in 1..VIDEO_MAX_PARTS || buffer.remaining() != 16 * count) null
            else List(count) { buffer.long to buffer.long }
        }
        val orientation = sections[ORIENTATION]?.let { if (it.size == 2) it[0].toInt() to it[1].toInt() else -1 to -1 } ?: (0 to 0)
        val audio = sections[AUDIO]?.let { bytes ->
            if (bytes.size != 3) null else ByteBuffer.wrap(bytes).let { it.get().toInt() to it.short.toInt() }
        } ?: (0 to VIDEO_FULL_VOLUME)
        val aspect = sections[ASPECT]?.let { if (it.size == 1) EditorAspect.entries.getOrNull(it[0].toInt()) else null }
            ?: EditorAspect.FREE.takeIf { ASPECT !in sections }
        if (crop == null || parts == null || aspect == null || !valid(crop, parts, orientation, audio, source)) null
        else EditorEntry(EditRecipe(crop, EditOrientation(orientation.first, orientation.second == 1),
            video = VideoEdit(parts.map { (start, end) -> VideoRange(start, end) }, audio.first == 1, audio.second)), aspect)
    } catch (_: BufferUnderflowException) {
        null
    }

    private fun valid(crop: EditCrop, parts: List<Pair<Long, Long>>, orientation: Pair<Int, Int>, audio: Pair<Int, Int>,
        source: VideoSource): Boolean {
        if (crop.left < 0 || crop.top < 0 || crop.right > source.width || crop.bottom > source.height) return false
        if (crop.right <= crop.left || crop.bottom <= crop.top) return false
        if (orientation.first !in 0..3 || orientation.second !in 0..1 || audio.first !in 0..1 || audio.second !in 0..VIDEO_MAX_VOLUME) {
            return false
        }
        val minimum = source.minimumLengthMs()
        return parts.first().first >= 0 && parts.last().second <= source.durationMs &&
            parts.all { (start, end) -> end - start >= minimum } && parts.zipWithNext().all { (a, b) -> a.second <= b.first }
    }
}
