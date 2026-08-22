package com.mudlej.mjgallery.domain.preferences

import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.navigation.RootDestination
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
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
                pinnedPaletteSeed = PinnedPaletteSeed.MJ_FALLBACK,
                effect = AppEffect.FROSTED,
            ),
            AppPreferences(),
        )
    }

    @Test
    fun `copy changes one preference without mutating prior state`() {
        val original = AppPreferences()
        val updated = original.copy(
            selectedRoot = RootDestination.MEMORIES,
            locale = AppLocale.ARABIC,
            effect = AppEffect.LIVE,
        )

        assertEquals(RootDestination.TIMELINE, original.selectedRoot)
        assertEquals(AppLocale.SYSTEM, original.locale)
        assertEquals(RootDestination.MEMORIES, updated.selectedRoot)
        assertEquals(AppLocale.ARABIC, updated.locale)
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
    fun `palette seed rejects values outside unsigned ARGB boundary`() {
        assertEquals(0L, PinnedPaletteSeed(0).argb)
        assertEquals(0xffff_ffffL, PinnedPaletteSeed(0xffff_ffffL).argb)
        assertThrows(IllegalArgumentException::class.java) { PinnedPaletteSeed(-1) }
        assertThrows(IllegalArgumentException::class.java) { PinnedPaletteSeed(0x1_0000_0000L) }
    }

    @Test
    fun `supported pinned palette seeds are stable and distinct`() {
        assertEquals(
            listOf(0xff6750a4L, 0xff006874L, 0xff386a20L, 0xff984061L),
            PinnedPaletteSeed.SUPPORTED.map { it.argb },
        )
        assertEquals(PinnedPaletteSeed.VIOLET, PinnedPaletteSeed.MJ_FALLBACK)
    }
}
