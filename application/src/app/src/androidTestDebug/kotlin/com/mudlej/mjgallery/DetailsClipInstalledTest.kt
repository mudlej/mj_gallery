package com.mudlej.mjgallery

import com.mudlej.mjgallery.design.sensitiveClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailsClipInstalledTest {
    @Test fun copiedDetailsAreMarkedSensitive() {
        val clip = sensitiveClip("Folder", "Pictures/Secret")
        assertEquals("Pictures/Secret", clip.getItemAt(0).text.toString())
        assertTrue(clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
    }
}
