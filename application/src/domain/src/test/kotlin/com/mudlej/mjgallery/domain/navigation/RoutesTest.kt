package com.mudlej.mjgallery.domain.navigation

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RoutesTest {
    @Test
    fun `settings hub admits only canonical direct children`() {
        assertTrue(emptyList<SecondaryRouteDescriptor>().isValidSecondaryRouteStack())
        assertTrue(listOf(SettingsRouteDescriptor).isValidSecondaryRouteStack())
        SettingsCategory.entries.forEach { category ->
            assertTrue(
                listOf(SettingsRouteDescriptor, SettingsCategoryRouteDescriptor(category))
                    .isValidSecondaryRouteStack(),
            )
        }
        assertTrue(
            listOf(SettingsRouteDescriptor, AboutRouteDescriptor, OpenSourceLicensesRouteDescriptor)
                .isValidSecondaryRouteStack(),
        )
        assertTrue(
            listOf(SettingsRouteDescriptor, DiagnosticsRouteDescriptor, DiagnosticExportReviewRouteDescriptor)
                .isValidSecondaryRouteStack(),
        )
    }

    @Test
    fun `settings appearance category is terminal`() {
        assertFalse(
            listOf(
                SettingsRouteDescriptor,
                SettingsCategoryRouteDescriptor(SettingsCategory.APPEARANCE),
                AboutRouteDescriptor,
            ).isValidSecondaryRouteStack(),
        )
    }
}
