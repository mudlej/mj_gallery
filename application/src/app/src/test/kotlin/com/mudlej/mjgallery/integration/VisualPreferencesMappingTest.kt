package com.mudlej.mjgallery.integration

import com.mudlej.mjgallery.design.MjEffectMode
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.design.MjVisualPreferences
import com.mudlej.mjgallery.domain.preferences.AppEffect
import com.mudlej.mjgallery.domain.preferences.AppPalette
import com.mudlej.mjgallery.domain.preferences.AppPreferences
import com.mudlej.mjgallery.domain.preferences.AppTheme
import com.mudlej.mjgallery.domain.preferences.PinnedPaletteSeed
import com.mudlej.mjgallery.feature.settings.SettingsPinnedPalette
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

class VisualPreferencesMappingTest {
    @Test
    fun `every supported persisted seed survives recreation and visual mapping`() {
        assertEquals(PinnedPaletteSeed.MJ_FALLBACK.argb, MjVisualPreferences().pinnedPaletteSeedArgb)
        PinnedPaletteSeed.SUPPORTED.forEach { seed ->
            val persisted = AppPreferences(
                theme = AppTheme.DARK,
                palette = AppPalette.PINNED,
                pinnedPaletteSeed = seed,
                effect = AppEffect.FROSTED,
            )
            val recreated = AppPreferences(
                selectedRoot = persisted.selectedRoot,
                locale = persisted.locale,
                theme = persisted.theme,
                palette = persisted.palette,
                pinnedPaletteSeed = PinnedPaletteSeed(persisted.pinnedPaletteSeed.argb),
                effect = persisted.effect,
            )

            assertEquals(
                seed.argb,
                recreated.toVisualPreferences().pinnedPaletteSeedArgb,
                "seed=${seed.argb.toString(16)}",
            )
            assertEquals(MjThemeMode.DARK, recreated.toVisualPreferences().theme)
            assertEquals(MjPalette.PINNED, recreated.toVisualPreferences().palette)
            assertEquals(MjEffectMode.FROSTED, recreated.toVisualPreferences().effect)
        }
        assertEquals(
            PinnedPaletteSeed.SUPPORTED.size,
            PinnedPaletteSeed.SUPPORTED.map {
                AppPreferences(palette = AppPalette.PINNED, pinnedPaletteSeed = it)
                    .toVisualPreferences()
                    .pinnedPaletteSeedArgb
            }.distinct().size,
        )
    }

    @Test
    fun `appearance choices map one to one onto all supported persisted seeds`() {
        val choicesBySeed = PinnedPaletteSeed.SUPPORTED.associateWith { SettingsPinnedPalette.fromSeed(it) }

        assertEquals(PinnedPaletteSeed.SUPPORTED.size, choicesBySeed.size)
        choicesBySeed.forEach { (seed, choice) ->
            assertNotNull(choice, "No appearance choice for seed=${seed.argb.toString(16)}")
            assertEquals(seed, choice?.seed)
        }
        assertEquals(SettingsPinnedPalette.entries.size, choicesBySeed.values.filterNotNull().distinct().size)
    }
}
