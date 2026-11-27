package com.mudlej.mjgallery

import android.app.Activity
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
}
