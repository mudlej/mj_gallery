package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.media.edit.Looks
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LookSheetTest {
    private fun ids(chosen: String?) = shownLooks(chosen?.let { checkNotNull(Looks.byId(it)) }).map { it.id }

    @Test fun `the row offers the few looks when none or one of them is chosen`() {
        val few = listOf("none", "vivid", "warm", "cool", "mono")
        assertEquals(few, ids(null))
        few.forEach { assertEquals(few, ids(it)) }
    }

    @Test fun `a chosen look outside the few takes the last place`() {
        assertEquals(listOf("none", "vivid", "warm", "cool", "golden"), ids("golden"))
        assertEquals(listOf("none", "vivid", "warm", "cool", "mono_film"), ids("mono_film"))
    }
}
