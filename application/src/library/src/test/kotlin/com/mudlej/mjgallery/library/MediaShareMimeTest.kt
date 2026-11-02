package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MediaShareMimeTest {
    @Test fun `same type images videos and mixed batches advertise compatible MIME types`() {
        val jpeg = tile(MediaKind.IMAGE, "image/jpeg")
        val png = tile(MediaKind.IMAGE, "image/png")
        val mp4 = tile(MediaKind.VIDEO, "video/mp4")
        assertEquals("image/jpeg", mediaShareMimeType(listOf(jpeg)))
        assertEquals("image/*", mediaShareMimeType(listOf(jpeg, png)))
        assertEquals("video/mp4", mediaShareMimeType(listOf(mp4, mp4)))
        assertEquals("*/*", mediaShareMimeType(listOf(jpeg, mp4)))
        assertEquals("image/*", mediaShareMimeType(listOf(tile(MediaKind.IMAGE, "application/octet-stream"))))
    }
    private fun tile(kind: MediaKind, mime: String) = MediaTile(requireNotNull(MediaKey.create("external_primary", kind, 1).getOrNull()),
        "media", mime, 20, 20, 0, 1, 1, 1, 30)
}
