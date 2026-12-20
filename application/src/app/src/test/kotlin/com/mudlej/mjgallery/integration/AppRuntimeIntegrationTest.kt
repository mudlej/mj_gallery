package com.mudlej.mjgallery.integration

import com.mudlej.mjgallery.design.MjRootDestination
import com.mudlej.mjgallery.diagnostics.ProcessRouteCategory
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.navigation.AboutKey
import com.mudlej.mjgallery.navigation.AlbumKey
import com.mudlej.mjgallery.navigation.DiagnosticExportReviewKey
import com.mudlej.mjgallery.navigation.DiagnosticsKey
import com.mudlej.mjgallery.navigation.FavoritesKey
import com.mudlej.mjgallery.navigation.FolderKey
import com.mudlej.mjgallery.navigation.HiddenKey
import com.mudlej.mjgallery.navigation.LicenseDetailsKey
import com.mudlej.mjgallery.navigation.LicensesKey
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.navigation.SettingsPageKey
import com.mudlej.mjgallery.navigation.SettingsKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppRuntimeIntegrationTest {
    @Test
    fun `every live route maps to its process summary category with zero operations`() {
        val routes = mapOf(
            RootKey(RootDestination.TIMELINE) to ProcessRouteCategory.TIMELINE,
            RootKey(RootDestination.ALBUMS) to ProcessRouteCategory.ALBUMS,
            RootKey(RootDestination.FOLDERS) to ProcessRouteCategory.FOLDERS,
            RootKey(RootDestination.MEMORIES) to ProcessRouteCategory.MEMORIES,
            RootKey(RootDestination.TRASH) to ProcessRouteCategory.TRASH,
            AlbumKey(AlbumId("external_primary", "DCIM/Camera/")) to ProcessRouteCategory.ALBUMS,
            FolderKey(FolderId("external_primary", "DCIM/")) to ProcessRouteCategory.FOLDERS,
            HiddenKey to ProcessRouteCategory.TRASH,
            FavoritesKey to ProcessRouteCategory.MEMORIES,
            SettingsKey to ProcessRouteCategory.SETTINGS,
            SettingsPageKey() to ProcessRouteCategory.SETTINGS,
            AboutKey to ProcessRouteCategory.ABOUT,
            LicensesKey to ProcessRouteCategory.LICENSES,
            LicenseDetailsKey("license") to ProcessRouteCategory.LICENSES,
            DiagnosticsKey to ProcessRouteCategory.DIAGNOSTICS,
            DiagnosticExportReviewKey to ProcessRouteCategory.DIAGNOSTICS,
            com.mudlej.mjgallery.navigation.SearchKey to ProcessRouteCategory.TIMELINE,
        )

        routes.forEach { (route, expectedCategory) ->
            val summary = route.toStageZeroProcessSummary()
            assertEquals(expectedCategory, summary.route)
            assertEquals(0, summary.activeAcceptedOperationCount)
            assertTrue(summary.representedOperations.isEmpty())
        }
    }

    @Test
    fun `root navigation dispatch maps every UI destination to its domain route`() {
        MjRootDestination.entries.forEach { selected ->
            assertEquals(RootDestination.valueOf(selected.name), selected.toRootDestination())
        }
    }

}
