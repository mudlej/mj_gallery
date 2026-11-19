package com.mudlej.mjgallery.domain.navigation

import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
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

    @Test
    fun `exact album route is admitted only beneath Albums`() {
        val routes = listOf(AlbumRouteDescriptor(AlbumId("external_primary", "DCIM/Camera/")))

        assertTrue(routes.isValidForRoot(RootDestination.ALBUMS))
        assertFalse(routes.isValidForRoot(RootDestination.TIMELINE))
        assertFalse(routes.isValidSecondaryRouteStack())
    }

    @Test
    fun `folder root is represented by the root route and never a persisted empty folder id`() {
        val nested = listOf(FolderRouteDescriptor(FolderId("external_primary", "Pictures/")))
        val root = listOf(FolderRouteDescriptor(FolderId("external_primary", "")))

        assertTrue(nested.isValidForRoot(RootDestination.FOLDERS))
        assertFalse(root.isValidForRoot(RootDestination.FOLDERS))
    }

    @Test
    fun hiddenRouteIsValidOnlyAloneUnderTrash() {
        assertTrue(listOf(HiddenRouteDescriptor).isValidForRoot(RootDestination.TRASH))
        assertFalse(listOf(HiddenRouteDescriptor).isValidForRoot(RootDestination.TIMELINE))
        assertFalse(listOf(HiddenRouteDescriptor, SettingsRouteDescriptor).isValidForRoot(RootDestination.TRASH))
    }
}
