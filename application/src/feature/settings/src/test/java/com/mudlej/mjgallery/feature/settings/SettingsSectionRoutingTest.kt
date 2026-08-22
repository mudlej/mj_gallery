package com.mudlej.mjgallery.feature.settings

import com.mudlej.mjgallery.domain.navigation.SettingsSection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SettingsSectionRoutingTest {
    @Test
    fun `typed sections target their stable settings items`() {
        assertEquals(0, settingsSectionItemIndex(SettingsSection.LANGUAGE, includesPinnedPalette = false))
        assertEquals(1, settingsSectionItemIndex(SettingsSection.APPEARANCE, includesPinnedPalette = false))
        assertEquals(5, settingsSectionItemIndex(SettingsSection.DIAGNOSTICS, includesPinnedPalette = false))
    }

    @Test
    fun `diagnostics target follows the conditional pinned palette item`() {
        assertEquals(6, settingsSectionItemIndex(SettingsSection.DIAGNOSTICS, includesPinnedPalette = true))
    }
}
