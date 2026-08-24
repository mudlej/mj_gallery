package com.mudlej.mjgallery.feature.settings

import com.mudlej.mjgallery.domain.navigation.SettingsSection
import com.mudlej.mjgallery.domain.preferences.AppPalette
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SettingsSectionRoutingTest {
    @Test
    fun `typed sections target stable simplified settings items`() {
        assertEquals(0, settingsSectionItemIndex(SettingsSection.LANGUAGE))
        assertEquals(1, settingsSectionItemIndex(SettingsSection.APPEARANCE))
        assertEquals(4, settingsSectionItemIndex(SettingsSection.DIAGNOSTICS))
    }

    @Test
    fun `eleven named palettes expose distinct seed circles while Dynamic has no seed circle`() {
        assertNull(palettePreviewArgb(AppPalette.DYNAMIC))
        val namedSwatches = AppPalette.entries
            .filterNot { it == AppPalette.DYNAMIC }
            .mapNotNull(::palettePreviewArgb)

        assertEquals(11, namedSwatches.size)
        assertEquals(11, namedSwatches.distinct().size)
    }

    @Test
    fun `palette grid uses stable adaptive column counts`() {
        assertEquals(3, paletteColumnCount(0f))
        assertEquals(3, paletteColumnCount(279.99f))
        assertEquals(4, paletteColumnCount(280f))
        assertEquals(5, paletteColumnCount(480f))
        assertEquals(6, paletteColumnCount(720f))
    }
}
