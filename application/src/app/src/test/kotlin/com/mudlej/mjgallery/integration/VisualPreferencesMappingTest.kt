package com.mudlej.mjgallery.integration

import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.domain.preferences.AppPalette
import com.mudlej.mjgallery.domain.preferences.AppPreferences
import com.mudlej.mjgallery.domain.preferences.AppTheme
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class VisualPreferencesMappingTest {
    @Test
    fun `every persisted theme maps exhaustively to design theme mode`() {
        assertEquals(
            listOf(MjThemeMode.SYSTEM, MjThemeMode.LIGHT, MjThemeMode.DARK),
            AppTheme.entries.map(AppTheme::toMjThemeMode),
        )
    }

    @Test
    fun `every persisted palette maps one to one to design palette`() {
        assertEquals(
            listOf(
                MjPalette.DYNAMIC,
                MjPalette.VIOLET,
                MjPalette.INDIGO,
                MjPalette.BLUE,
                MjPalette.OCEAN,
                MjPalette.TEAL,
                MjPalette.FOREST,
                MjPalette.LIME,
                MjPalette.AMBER,
                MjPalette.ORANGE,
                MjPalette.RED,
                MjPalette.ROSE,
            ),
            AppPalette.entries.map(AppPalette::toMjPalette),
        )
        assertEquals(
            AppPalette.entries,
            AppPalette.entries.map { palette ->
                AppPreferences(palette = palette).copy().palette
            },
        )
    }
}
