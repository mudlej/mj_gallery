package com.mudlej.mjgallery.preferences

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
    fun `timeline grid profiles default independently to automatic`() {
        val preferences = AppPreferences()

        assertEquals(
            TimelineGridColumnChoice.AUTOMATIC,
            preferences.timelineGridColumns(TimelineGridProfile.COMPACT),
        )
        assertEquals(
            TimelineGridColumnChoice.AUTOMATIC,
            preferences.timelineGridColumns(TimelineGridProfile.EXPANDED),
        )
    }

    @Test
    fun `non Timeline media surfaces own one independent density and collection layouts`() {
        val preferences = AppPreferences(
            compactTimelineGridColumns = TimelineGridColumnChoice.TWO,
            expandedTimelineGridColumns = TimelineGridColumnChoice.SIX,
            albumContentGridDensity = MediaGridDensity.FOUR,
            folderMediaGridDensity = MediaGridDensity.EIGHT,
            albumsLayout = CollectionLayout.LIST,
            foldersLayout = CollectionLayout.GRID,
        )

        assertEquals(TimelineGridColumnChoice.TWO, preferences.timelineGridColumns(TimelineGridProfile.COMPACT))
        assertEquals(TimelineGridColumnChoice.SIX, preferences.timelineGridColumns(TimelineGridProfile.EXPANDED))
        assertEquals(MediaGridDensity.FOUR, preferences.mediaGridDensity(MediaGridSurface.ALBUM_CONTENT, TimelineGridProfile.COMPACT))
        assertEquals(MediaGridDensity.EIGHT, preferences.mediaGridDensity(MediaGridSurface.FOLDER_MEDIA, TimelineGridProfile.COMPACT))
        assertEquals(MediaGridDensity.AUTOMATIC, preferences.mediaGridDensity(MediaGridSurface.ALBUM_CONTENT, TimelineGridProfile.EXPANDED))
        assertEquals(CollectionLayout.LIST, preferences.albumsLayout)
        assertEquals(CollectionLayout.GRID, preferences.foldersLayout)
    }

    @Test
    fun `timeline grid choices expose exact valid sets per profile`() {
        assertEquals(
            listOf(
                TimelineGridColumnChoice.AUTOMATIC,
                TimelineGridColumnChoice.TWO,
                TimelineGridColumnChoice.THREE,
                TimelineGridColumnChoice.FOUR,
                TimelineGridColumnChoice.FIVE,
            ),
            TimelineGridColumnChoice.entries.filter { it.isValidFor(TimelineGridProfile.COMPACT) },
        )
        assertEquals(
            TimelineGridColumnChoice.entries,
            TimelineGridColumnChoice.entries.filter { it.isValidFor(TimelineGridProfile.EXPANDED) },
        )
        assertEquals(TimelineGridColumnChoice.TEN, TimelineGridColumnChoice.fixed(10))
        assertEquals(null, TimelineGridColumnChoice.fixed(1))
        assertEquals(null, TimelineGridColumnChoice.fixed(11))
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

    @Test
    fun `persisted enum names remain exact`() {
        assertEquals(listOf("SYSTEM", "ENGLISH", "ARABIC"), AppLocale.entries.map { it.name })
        assertEquals(listOf("SYSTEM", "LIGHT", "DARK"), AppTheme.entries.map { it.name })
        assertEquals(listOf("GRID", "LIST"), CollectionLayout.entries.map { it.name })
        assertEquals(
            listOf("COMPACT", "EXPANDED"),
            TimelineGridProfile.entries.map { it.name },
        )
        assertEquals(
            listOf("AUTOMATIC", "TWO", "THREE", "FOUR", "FIVE", "SIX", "SEVEN", "EIGHT", "NINE", "TEN"),
            TimelineGridColumnChoice.entries.map { it.name },
        )
        assertEquals(
            listOf("AUTOMATIC", "TWO", "THREE", "FOUR", "FIVE", "SIX", "SEVEN", "EIGHT", "NINE", "TEN"),
            MediaGridDensity.entries.map { it.name },
        )
    }
}
