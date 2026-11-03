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
    @Test fun `keep both chooses the first gap and checks disk after provider collisions`() {
        val checked = mutableListOf<String>()
        val result = availableTransferName("photo.JPG", setOf("PHOTO.jpg", "photo (1).jpg", "photo (3).jpg")) {
            checked += it
            it == "photo (2).JPG"
        }
        assertEquals("photo (4).JPG", result)
        assertEquals(listOf("photo (2).JPG", "photo (4).JPG"), checked)
    }
    @Test fun `name prefix escapes SQL wildcards without losing extensions or unicode`() {
        assertEquals("my.photo%", transferNamePrefix("my.photo.JPG"))
        assertEquals("photo%", transferNamePrefix("photo"))
        assertEquals("صورة%", transferNamePrefix("صورة.jpg"))
        assertEquals("100\\%\\_a\\\\b%", transferNamePrefix("100%_a\\b.jpg"))
        assertEquals("صورة (1).jpg", availableTransferName("صورة.jpg", setOf("صورة.JPG")) { false })
    }
    @Test fun `thousands of collisions require a disk check only for the free name`() {
        val taken = (0..3000).mapTo(HashSet()) { numberedTransferName("photo.jpg", it) }
        var checks = 0
        assertEquals("photo (3001).jpg", availableTransferName("photo.jpg", taken) { checks++; false })
        assertEquals(1, checks)
    }
}
