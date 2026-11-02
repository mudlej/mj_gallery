package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKind
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TransferPolicyTest {
    @Test fun `folder names cannot escape their parent or introduce hidden paths`() {
        listOf("", " ", ".", "..", "../x", "x/y", "x\\y", ".hidden", "name.", " leading", "a:b", "a\u0000b")
            .forEach { assertFalse(validTransferFolderName(it), it) }
        listOf("Trips", "صوري", "2026 (1)", "Family photos").forEach { assertTrue(validTransferFolderName(it), it) }
    }
    @Test fun `existing album and folder destinations have no media kind or root whitelist`() {
        for (kinds in listOf(setOf(MediaKind.IMAGE), setOf(MediaKind.VIDEO), MediaKind.entries.toSet())) {
            for (path in listOf("Pictures/Trips/", "DCIM/صور/", "Movies/", "Download/Trips/",
                "Documents/Videos/", "Music/Clips/", "My media/", "Android/media/org.example/Shared/")) {
                assertTrue(validTransferDestination(FolderId("external_primary", path), kinds), "$path $kinds")
                assertTrue(validTransferDestination(FolderId("card", path), kinds), "$path $kinds")
            }
        }
    }
    @Test fun `destination validation still rejects roots and traversal`() {
        val mixed = MediaKind.entries.toSet()
        for (path in listOf("", "/Pictures/", "Pictures/../Music/", "Pictures/./", "Pictures//Trips/", "Pictures/a\u0000b/")) {
            assertFalse(validTransferDestination(FolderId("card", path), mixed), path)
        }
    }
    @Test fun `keep both numbering preserves extensions and handles names without one`() {
        assertEquals("photo.jpg", numberedTransferName("photo.jpg", 0))
        assertEquals("photo (1).jpg", numberedTransferName("photo.jpg", 1))
        assertEquals("my.photo (2).JPG", numberedTransferName("my.photo.JPG", 2))
        assertEquals("photo (1)", numberedTransferName("photo", 1))
        assertEquals("صورة (12).png", numberedTransferName("صورة.png", 12))
    }
}
