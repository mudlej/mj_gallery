package com.mudlej.mjgallery.domain.preferences

import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.navigation.RootDestination
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class AppPreferencesTest {
    @Test
    fun `defaults are stable system settings with Timeline as cold-start root`() {
        assertEquals(
            AppPreferences(
                selectedRoot = RootDestination.TIMELINE,
                locale = AppLocale.SYSTEM,
                theme = AppTheme.SYSTEM,
                palette = AppPalette.DYNAMIC,
            ),
            AppPreferences(),
        )
    }

    @Test
    fun `copy changes named preferences without mutating prior state`() {
        val original = AppPreferences()
        val updated = original.copy(
            selectedRoot = RootDestination.MEMORIES,
            locale = AppLocale.ARABIC,
            theme = AppTheme.DARK,
            palette = AppPalette.FOREST,
        )

        assertEquals(RootDestination.TIMELINE, original.selectedRoot)
        assertEquals(AppLocale.SYSTEM, original.locale)
        assertEquals(AppTheme.SYSTEM, original.theme)
        assertEquals(AppPalette.DYNAMIC, original.palette)
        assertEquals(RootDestination.MEMORIES, updated.selectedRoot)
        assertEquals(AppLocale.ARABIC, updated.locale)
        assertEquals(AppTheme.DARK, updated.theme)
        assertEquals(AppPalette.FOREST, updated.palette)
        assertNotEquals(original, updated)
    }

    @Test
    fun `load states distinguish gating failure from ready preferences`() {
        val id = (DiagnosticId.create("diagnostic_1") as Either.Right).value
        val failed = PreferenceLoadState.Failed(
            PreferenceReadFailure(PreferenceFailureCode.STORAGE_UNAVAILABLE, id),
        )

        assertEquals(PreferenceLoadState.Loading, PreferenceLoadState.Loading)
        assertEquals(AppPreferences(), (PreferenceLoadState.Ready(AppPreferences())).preferences)
        assertEquals(PreferenceFailureCode.STORAGE_UNAVAILABLE, failed.failure.code)
    }

    @Test
    fun `named palette choices are stable and distinct`() {
        assertEquals(
            listOf(
                AppPalette.DYNAMIC,
                AppPalette.VIOLET,
                AppPalette.INDIGO,
                AppPalette.BLUE,
                AppPalette.OCEAN,
                AppPalette.TEAL,
                AppPalette.FOREST,
                AppPalette.LIME,
                AppPalette.AMBER,
                AppPalette.ORANGE,
                AppPalette.RED,
                AppPalette.ROSE,
            ),
            AppPalette.entries,
        )
    }
}
