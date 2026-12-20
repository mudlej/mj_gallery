package com.mudlej.mjgallery

import android.app.Activity
import android.content.Intent
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PickImageTest {
    private fun tile(kind: MediaKind, mime: String) =
        MediaTile(MediaKey.create("external_primary", kind, 7).getOrNull()!!, "a", mime, 40, 30, 0, 1, 1, 7, 99)

    @Test fun `only an accepted result carries the picked item`() {
        assertEquals("picked", pickedImage(Activity.RESULT_OK, "picked"))
        assertNull(pickedImage(Activity.RESULT_CANCELED, "picked"))
        assertNull(pickedImage(Activity.RESULT_FIRST_USER, "picked"))
        assertNull(pickedImage<String>(Activity.RESULT_OK, null))
    }

    @Test fun `still and animated images can be picked and videos cannot`() {
        assertTrue(tile(MediaKind.IMAGE, "image/jpeg").pickableImage())
        assertTrue(tile(MediaKind.IMAGE, "image/gif").pickableImage())
        assertTrue(tile(MediaKind.IMAGE, "image/webp").pickableImage())
        assertFalse(tile(MediaKind.VIDEO, "video/mp4").pickableImage())
    }

    @Test fun `the app's own picker takes still and animated images only`() {
        assertEquals(PickRequest.INTERNAL, PickRequest.of(null, null, null, false))
        assertTrue(PickRequest.INTERNAL.accepts(tile(MediaKind.IMAGE, "image/jpeg")))
        assertTrue(PickRequest.INTERNAL.accepts(tile(MediaKind.IMAGE, "image/gif")))
        assertFalse(PickRequest.INTERNAL.accepts(tile(MediaKind.VIDEO, "video/mp4")))
    }

    @Test fun `another app can ask for images, videos or both`() {
        val images = PickRequest.of(Intent.ACTION_GET_CONTENT, "image/*", null, false)
        assertTrue(images.accepts(tile(MediaKind.IMAGE, "image/png")))
        assertFalse(images.accepts(tile(MediaKind.VIDEO, "video/mp4")))

        val videos = PickRequest.of(Intent.ACTION_GET_CONTENT, "video/*", null, false)
        assertTrue(videos.accepts(tile(MediaKind.VIDEO, "video/mp4")))
        assertFalse(videos.accepts(tile(MediaKind.IMAGE, "image/png")))

        val both = PickRequest.of(Intent.ACTION_GET_CONTENT, "*/*", null, false)
        assertTrue(both.accepts(tile(MediaKind.IMAGE, "image/png")))
        assertTrue(both.accepts(tile(MediaKind.VIDEO, "video/mp4")))

        val picked = PickRequest.of(Intent.ACTION_PICK, "vnd.android.cursor.dir/image", null, false)
        assertTrue(picked.accepts(tile(MediaKind.IMAGE, "image/jpeg")))
        assertFalse(picked.accepts(tile(MediaKind.VIDEO, "video/mp4")))

        val mixed = PickRequest.of(Intent.ACTION_GET_CONTENT, "*/*", arrayOf("image/jpeg", "video/mp4"), true)
        assertTrue(mixed.accepts(tile(MediaKind.IMAGE, "image/jpeg")))
        assertTrue(mixed.accepts(tile(MediaKind.VIDEO, "video/mp4")))
        assertFalse(mixed.accepts(tile(MediaKind.IMAGE, "image/png")))
        assertTrue(mixed.multiple)
        assertTrue(mixed.external)
    }

    @Test fun `null and blank extra mime types are ignored`() {
        val filtered = PickRequest.of(Intent.ACTION_GET_CONTENT, "image/*", arrayOf("image/jpeg", null, "", "  "), false)
        assertTrue(filtered.accepts(tile(MediaKind.IMAGE, "image/jpeg")))
        assertFalse(filtered.accepts(tile(MediaKind.IMAGE, "image/png")))
        assertFalse(filtered.accepts(tile(MediaKind.VIDEO, "video/mp4")))

        val fallback = PickRequest.of(Intent.ACTION_GET_CONTENT, "video/*", arrayOf(null, "", "  "), false)
        assertTrue(fallback.accepts(tile(MediaKind.VIDEO, "video/mp4")))
        assertFalse(fallback.accepts(tile(MediaKind.IMAGE, "image/png")))
    }

    @Test fun `mime patterns match by type and wildcard`() {
        assertTrue(mimeMatches("image/*", "image/HEIC"))
        assertFalse(mimeMatches("image/jpeg", "image/png"))
        assertTrue(mimeMatches("*/*", "video/mp4"))
    }
}
