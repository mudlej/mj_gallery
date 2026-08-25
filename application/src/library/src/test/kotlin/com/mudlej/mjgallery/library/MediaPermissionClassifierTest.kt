package com.mudlej.mjgallery.library

import android.Manifest
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MediaPermissionClassifierTest {
    @Test
    fun `api 30 through 32 use one shared broad grant`() {
        for (sdk in 30..32) {
            assertEquals(
                MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                classifyMediaAccess(sdk, imageGranted = true, videoGranted = false, selectedGranted = false),
            )
            assertEquals(
                MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED),
                classifyMediaAccess(sdk, false, false, true),
            )
        }
    }

    @Test
    fun `api 33 classifies broad kinds independently and ignores selected`() {
        assertEquals(
            MediaAccessScope(MediaGrant.FULL, MediaGrant.DENIED),
            classifyMediaAccess(33, true, false, true),
        )
        assertEquals(
            MediaAccessScope(MediaGrant.DENIED, MediaGrant.FULL),
            classifyMediaAccess(33, false, true, false),
        )
    }

    @Test
    fun `api 34 selected is fallback and broad grant wins per kind`() {
        assertEquals(
            MediaAccessScope(MediaGrant.FULL, MediaGrant.SELECTED),
            classifyMediaAccess(34, true, false, true),
        )
        assertEquals(
            MediaAccessScope(MediaGrant.SELECTED, MediaGrant.FULL),
            classifyMediaAccess(36, false, true, true),
        )
        assertEquals(
            MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED),
            classifyMediaAccess(36, false, false, false),
        )
    }

    @Test
    fun `launcher asks only represented broad kinds and adds selected permission on api 34`() {
        assertArrayEquals(
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE),
            permissionsForMediaAccessRequest(32, setOf(MediaAccessKind.IMAGE)),
        )
        assertArrayEquals(
            arrayOf(Manifest.permission.READ_MEDIA_VIDEO),
            permissionsForMediaAccessRequest(33, setOf(MediaAccessKind.VIDEO)),
        )
        assertArrayEquals(
            arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            ),
            permissionsForMediaAccessRequest(34, setOf(MediaAccessKind.IMAGE)),
        )
    }
}
