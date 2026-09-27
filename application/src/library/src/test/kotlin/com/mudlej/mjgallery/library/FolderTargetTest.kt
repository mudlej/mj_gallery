package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class FolderTargetTest {
    private val volume = "card:صور🚀"
    private val folder = FolderId(volume, "Pictures/رحلات:2026/🚀/")
    private val key = requireNotNull(MediaKey.create(volume, MediaKind.IMAGE, 71).getOrNull())
    private val position = TimelinePosition(1_234, 42, key)
    private val tile = MediaTile(key, "photo.jpg", "image/jpeg", 100, 100, 0, 1_234, 42, 1, 100)

    @Test
    fun `typed targets derive exactly the display identities of each entry kind`() {
        assertEquals(FolderEntry.Volume(volume).stableKey, FolderTarget.Volume(volume, 0).stableKey)
        assertEquals(FolderEntry.Directory(folder, 1, tile).stableKey, FolderTarget.Directory(folder, 0).stableKey)
        val item = TimelinePageItem(tile, position, 0, 1, 0, true)
        assertEquals(FolderEntry.Media(item, 1).stableKey, FolderTarget.Media(position, 0).stableKey)
        assertEquals("media:${volume.length}:$volume:IMAGE:71", FolderTarget.Media(position, 3).stableKey)
    }

    @Test
    fun `same path and media id remain distinct across volumes and media kinds`() {
        assertNotEquals(FolderTarget.Directory(folder, 0).stableKey,
            FolderTarget.Directory(folder.copy(volumeName = "other"), 0).stableKey)
        val video = requireNotNull(MediaKey.create(volume, MediaKind.VIDEO, 71).getOrNull())
        val otherVolume = requireNotNull(MediaKey.create("other", MediaKind.IMAGE, 71).getOrNull())
        assertNotEquals(FolderTarget.Media(position, 0).stableKey,
            FolderTarget.Media(position.copy(key = video), 0).stableKey)
        assertNotEquals(FolderTarget.Media(position, 0).stableKey,
            FolderTarget.Media(position.copy(key = otherVolume), 0).stableKey)
    }

    @Test
    fun `all target variants reject invalid fallback ordinals`() {
        assertThrows(IllegalArgumentException::class.java) { FolderTarget.Volume(volume, -1) }
        assertThrows(IllegalArgumentException::class.java) { FolderTarget.Directory(folder, -1) }
        assertThrows(IllegalArgumentException::class.java) { FolderTarget.Media(position, -1) }
        assertThrows(IllegalArgumentException::class.java) { FolderTarget.Volume(" ", 0) }
    }
}
