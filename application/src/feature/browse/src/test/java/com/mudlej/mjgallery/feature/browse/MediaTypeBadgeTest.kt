package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class MediaTypeBadgeTest {
    @Test fun `videos and GIFs are badged and other images are not`() {
        assertEquals(MediaBadge.VIDEO, tile(MediaKind.VIDEO, "video/mp4").badge(enabled = true))
        assertEquals(MediaBadge.GIF, tile(MediaKind.IMAGE, "image/gif").badge(enabled = true))
        assertNull(tile(MediaKind.IMAGE, "image/jpeg").badge(enabled = true))
    }

    @Test fun `nothing is badged once badges are turned off`() {
        assertNull(tile(MediaKind.VIDEO, "video/mp4").badge(enabled = false))
        assertNull(tile(MediaKind.IMAGE, "image/gif").badge(enabled = false))
        assertNull(tile(MediaKind.IMAGE, "image/jpeg").badge(enabled = false))
    }

    private fun tile(kind: MediaKind, mime: String) =
        MediaTile(requireNotNull(MediaKey.create("external_primary", kind, 1).getOrNull()), "1", mime, 20, 20, 0, 1, 1, 1, 1)
}
