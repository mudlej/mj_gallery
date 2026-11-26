package com.mudlej.mjgallery.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EditReplaceModeTest {
    @Test fun `the same format replaces in place and any other format converts`() {
        assertEquals(EditCommitMode.REPLACE, editReplaceMode("image/jpeg", "image/jpeg"))
        assertEquals(EditCommitMode.REPLACE, editReplaceMode("Video/MP4", "video/mp4"))
        assertEquals(EditCommitMode.REPLACE, editReplaceMode("image/webp", "image/webp"))
        for (source in listOf("image/heic", "image/heif", "image/avif")) assertEquals(EditCommitMode.CONVERT, editReplaceMode(source, "image/jpeg"))
        for (source in listOf("video/quicktime", "video/webm", "video/3gpp", "video/x-matroska")) {
            assertEquals(EditCommitMode.CONVERT, editReplaceMode(source, "video/mp4"))
        }
        assertEquals(EditCommitMode.REPLACE, editReplaceMode("video/webm", "video/webm"))
        assertEquals(EditCommitMode.REPLACE, editReplaceMode("video/3gpp", "video/3gpp"))
        assertEquals(EditCommitMode.REPLACE, editReplaceMode("video/mp4", "video/3gpp"))
        assertEquals(EditCommitMode.CONVERT, editReplaceMode("video/x-matroska", "video/webm"))
        assertEquals(EditCommitMode.CONVERT, editReplaceMode("video/webm", "video/mp4"))
    }
}
