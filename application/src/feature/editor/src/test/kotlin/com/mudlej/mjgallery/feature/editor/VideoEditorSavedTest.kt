package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.VideoEdit
import com.mudlej.mjgallery.media.edit.VideoRange
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VideoEditorSavedTest {
    private val source = videoSource()

    private fun entry(vararg parts: Pair<Long, Long>, muted: Boolean = false, volume: Int = 100, aspect: EditorAspect = EditorAspect.FREE) =
        EditorEntry(EditRecipe(EditCrop(10, 20, 1900, 1060), EditOrientation(3, true),
            video = VideoEdit(parts.map { VideoRange(it.first, it.second) }, muted, volume)), aspect)

    @Test fun `entries round-trip with every part, the audio and the aspect`() {
        val entries = listOf(entry(0L to 10_000L), entry(0L to 1_000L, 1_000L to 4_000L, 6_000L to 9_500L, muted = true, volume = 200,
            aspect = EditorAspect.R16_9), entry(*Array(20) { it * 500L to it * 500L + 400 }))
        assertEquals(entries, VideoEditorSaved.read(VideoEditorSaved.write(entries), source))
        assertEquals(entries[1], VideoEditorSaved.readOne(VideoEditorSaved.write(entries[1]), source))
        assertEquals(emptyList<EditorEntry>(), VideoEditorSaved.read(VideoEditorSaved.write(emptyList()), source))
    }

    @Test fun `a section of a later stage is skipped and an absent optional section is no change`() {
        val later = savedEntry(listOf(0L to 2_000L, 3_000L to 10_000L), extra = mapOf(900 to byteArrayOf(1, 2, 3, 4), 0xFFFF to ByteArray(0)))
        val read = checkNotNull(VideoEditorSaved.readOne(later, source))
        assertEquals(VideoEdit(listOf(VideoRange(0, 2_000), VideoRange(3_000, 10_000))), read.recipe.video)
        assertEquals(EditOrientation(), read.recipe.orientation)
        assertEquals(EditorAspect.FREE, read.aspect)
        assertEquals(EditCrop(0, 0, 1920, 1080), read.recipe.crop)
    }

    @Test fun `the version is explicit and a newer one, a wrong header or cut bytes are refused`() {
        val bytes = VideoEditorSaved.write(entry(0L to 10_000L))
        assertEquals(SavedSections.VERSION.toByte(), bytes[2])
        assertNull(VideoEditorSaved.read(bytes.copyOf().also { it[2] = 2 }, source))
        assertNull(VideoEditorSaved.read(bytes.copyOf().also { it[0] = 0 }, source))
        assertNull(VideoEditorSaved.read(bytes.copyOf(bytes.size - 1), source))
        assertNull(VideoEditorSaved.read(bytes + byteArrayOf(0), source))
        assertNull(VideoEditorSaved.read(ByteArray(0), source))
        val repeated = java.nio.ByteBuffer.allocate(23).putShort(0x4D4A).put(1).putInt(1).putInt(12)
            .putShort(1).putInt(0).putShort(1).putInt(0).array()
        assertNull(SavedSections.read(repeated))
        assertEquals(1, SavedSections.read(repeated.copyOf().also { it[17] = 2 })?.single()?.size?.minus(1))
    }

    @Test fun `values the source cannot hold are refused`() {
        assertNull(VideoEditorSaved.readOne(savedEntry(volume = 201), source))
        assertNull(VideoEditorSaved.readOne(savedEntry(listOf(0L to 10_001L)), source))
        assertNull(VideoEditorSaved.readOne(savedEntry(listOf(0L to 50L, 1_000L to 2_000L)), source))
        assertNull(VideoEditorSaved.readOne(savedEntry(listOf(0L to 2_000L, 1_000L to 3_000L)), source))
        assertNull(VideoEditorSaved.readOne(savedEntry(List(21) { it * 400L to it * 400L + 300 }), source))
        assertNull(VideoEditorSaved.readOne(SavedSections.write(listOf(mapOf(3 to ByteArray(18)))), source))
        assertTrue(VideoEditorSaved.readOne(savedEntry(listOf(0L to 100L, 100L to 10_000L)), source) != null)
    }

    @Test fun `twenty parts and thirty entries stay a few kilobytes`() {
        val many = List(30) { entry(*Array(20) { part -> part * 500L to part * 500L + 400 }) }
        val bytes = VideoEditorSaved.write(many)
        assertTrue(bytes.size < 12_000, "${bytes.size} bytes")
        assertArrayEquals(bytes, VideoEditorSaved.write(checkNotNull(VideoEditorSaved.read(bytes, source))))
    }
}
