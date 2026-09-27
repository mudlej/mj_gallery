package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.FolderTarget
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class FolderViewportStateTest {
    private val volume = "card:صور🚀"
    private val folder = FolderId(volume, "Pictures/رحلات:2026/🚀/")
    private val position = TimelinePosition(1_234, 42,
        requireNotNull(MediaKey.create(volume, MediaKind.VIDEO, 71).getOrNull()))

    @Test
    fun `all target kinds preserve historical fields unicode identity offset and header on round trip`() {
        val saved = SavedStateHandle()
        val targets = listOf(FolderTarget.Media(position, 12), FolderTarget.Directory(folder, 8), FolderTarget.Volume(volume, 3))
        for (target in targets) {
            val viewport = FolderViewport(target, -47, target is FolderTarget.Media)
            saved.writeFolderViewport(viewport)
            assertEquals(viewport, saved.folderViewport())
            assertEquals(target.stableKey, saved.get<String>("folders.key"))
            assertEquals(target.fallbackOrdinal, saved.get<Int>("folders.ordinal"))
            assertEquals(-47, saved.get<Int>("folders.offset"))
            when (target) {
                is FolderTarget.Media -> {
                    assertEquals(volume, saved.get<String>("folders.media.volume"))
                    assertEquals("VIDEO", saved.get<String>("folders.media.kind"))
                    assertEquals(71L, saved.get<Long>("folders.media.id"))
                    assertEquals(1_234L, saved.get<Long>("folders.media.instant"))
                    assertEquals(42L, saved.get<Long>("folders.media.added"))
                    assertNull(saved.get<Any>("folders.folder.volume"))
                    assertNull(saved.get<Any>("folders.volume"))
                }
                is FolderTarget.Directory -> {
                    assertEquals(volume, saved.get<String>("folders.folder.volume"))
                    assertEquals(folder.relativePath, saved.get<String>("folders.folder.path"))
                    assertNull(saved.get<Any>("folders.media.id"))
                    assertNull(saved.get<Any>("folders.volume"))
                }
                is FolderTarget.Volume -> {
                    assertEquals(volume, saved.get<String>("folders.volume"))
                    assertNull(saved.get<Any>("folders.folder.path"))
                    assertNull(saved.get<Any>("folders.media.id"))
                }
            }
        }
    }

    @Test
    fun `historical key-only volume and directory anchors restore without redundant payloads`() {
        val directory = FolderTarget.Directory(folder, 8)
        assertEquals(FolderViewport(directory, -9), SavedStateHandle(base(directory.stableKey, 8)).folderViewport())
        val root = FolderTarget.Directory(FolderId(volume, ""), 0)
        assertEquals(root, SavedStateHandle(base(root.stableKey, 0)).folderViewport()?.target)
        val volumeTarget = FolderTarget.Volume(volume, 3)
        assertEquals(volumeTarget, SavedStateHandle(base(volumeTarget.stableKey, 3)).folderViewport()?.target)
    }

    @Test
    fun `historical media position payload restores exact viewer identity and day header`() {
        val target = FolderTarget.Media(position, 12)
        val saved = SavedStateHandle(mediaFields() + base(target.stableKey, 12) + ("folders.header" to true))
        assertEquals(FolderViewport(target, -9, true), saved.folderViewport())
    }

    @Test
    fun `conflicting identity payloads and partial metadata safely discard the anchor`() {
        val media = base(FolderTarget.Media(position, 12).stableKey, 12) + mediaFields()
        val malformed = listOf(
            media + ("folders.media.id" to 72L),
            media + ("folders.media.volume" to "another-volume"),
            media + ("folders.media.kind" to "IMAGE"),
            media + ("folders.volume" to volume),
            media + ("folders.folder.path" to folder.relativePath),
            media - "folders.media.instant",
            media + ("folders.media.added" to -1L),
            media + ("folders.media.id" to -1L),
            base(folder.stableKey, 8) + ("folders.folder.volume" to volume),
            base(folder.stableKey, 8) + mapOf("folders.folder.volume" to volume, "folders.folder.path" to "Other/"),
            base(folder.stableKey, 8) + mediaFields(),
            base("volume:$volume", 3) + ("folders.volume" to "other"),
            base("volume:$volume", 3) + ("folders.folder.volume" to volume),
        )
        malformed.forEach { assertNull(SavedStateHandle(it).folderViewport(), it.toString()) }
    }

    @Test
    fun `wrong saved types and malformed length strings never reach target constructors`() {
        val media = base(FolderTarget.Media(position, 12).stableKey, 12) + mediaFields()
        val malformed = listOf(
            media + ("folders.key" to 12),
            media + ("folders.ordinal" to "12"),
            media + ("folders.ordinal" to -1),
            media + ("folders.offset" to 1L),
            media + ("folders.header" to "true"),
            media + ("folders.media.kind" to 2),
            media + ("folders.media.id" to 71),
            media + ("folders.media.instant" to "1234"),
            media + ("folders.media.volume" to listOf(volume)),
            base("volume:", 0),
            base("folder:-1:a:0:", 0),
            base("folder:2147483647:a:0:", 0),
            base("folder:1:a:-1:", 0),
            base("folder:1:a:3:xy", 0),
            base("unknown", 0),
        )
        malformed.forEach { assertNull(SavedStateHandle(it).folderViewport(), it.toString()) }
    }

    private fun base(key: String, ordinal: Int): Map<String, Any?> =
        mapOf("folders.key" to key, "folders.ordinal" to ordinal, "folders.offset" to -9)
    private fun mediaFields(): Map<String, Any?> = mapOf(
        "folders.media.volume" to volume,
        "folders.media.kind" to "VIDEO",
        "folders.media.id" to 71L,
        "folders.media.instant" to 1_234L,
        "folders.media.added" to 42L,
    )
}
