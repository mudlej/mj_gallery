package com.mudlej.mjgallery.domain.navigation

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RoutesTest {
    @Test
    fun `settings hub admits only canonical direct children`() {
        assertTrue(emptyList<SecondaryRouteDescriptor>().isValidSecondaryRouteStack())
        assertTrue(listOf(SettingsRouteDescriptor).isValidSecondaryRouteStack())
        assertTrue(
            listOf(SettingsRouteDescriptor, AppearanceRouteDescriptor())
                .isValidSecondaryRouteStack(),
        )
        AppearanceTarget.entries.forEach { target ->
            assertTrue(
                listOf(SettingsRouteDescriptor, AppearanceRouteDescriptor(target))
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
    fun `settings appearance route is terminal`() {
        assertFalse(
            listOf(
                SettingsRouteDescriptor,
                AppearanceRouteDescriptor(),
                AboutRouteDescriptor,
            ).isValidSecondaryRouteStack(),
        )
    }
}
