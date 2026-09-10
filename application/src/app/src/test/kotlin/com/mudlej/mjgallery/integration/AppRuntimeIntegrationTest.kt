package com.mudlej.mjgallery.integration

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.snap
import com.mudlej.mjgallery.design.MjRootDestination
import com.mudlej.mjgallery.ResumeRefreshGate
import com.mudlej.mjgallery.ResumeRefreshLifetime
import com.mudlej.mjgallery.diagnostics.ProcessRouteCategory
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.navigation.AboutKey
import com.mudlej.mjgallery.navigation.DiagnosticExportReviewKey
import com.mudlej.mjgallery.navigation.DiagnosticsKey
import com.mudlej.mjgallery.navigation.LicenseDetailsKey
import com.mudlej.mjgallery.navigation.LicensesKey
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.navigation.AppearanceKey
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
            SettingsKey to ProcessRouteCategory.SETTINGS,
            AppearanceKey() to ProcessRouteCategory.SETTINGS,
            AboutKey to ProcessRouteCategory.ABOUT,
            LicensesKey to ProcessRouteCategory.LICENSES,
            LicenseDetailsKey("license") to ProcessRouteCategory.LICENSES,
            DiagnosticsKey to ProcessRouteCategory.DIAGNOSTICS,
            DiagnosticExportReviewKey to ProcessRouteCategory.DIAGNOSTICS,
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

    @Test
    fun `shell routes atomically replace content without scale or timed fade`() {
        val transition = atomicShellRouteTransition()

        assertEquals(fadeIn(animationSpec = snap()), transition.targetContentEnter)
        assertEquals(fadeOut(animationSpec = snap()), transition.initialContentExit)
    }

    @Test
    fun `only configuration retained activity recreation suppresses its first resume refresh`() {
        val retainedLifetime = ResumeRefreshLifetime()
        val firstActivity = ResumeRefreshGate(skipFirstResume = retainedLifetime.hasResumed)
        assertEquals(true, firstActivity.onResume())
        retainedLifetime.markResumed()
        assertEquals(true, firstActivity.onResume())

        val configurationRecreatedActivity = ResumeRefreshGate(
            skipFirstResume = retainedLifetime.hasResumed,
        )
        assertEquals(false, configurationRecreatedActivity.onResume())
        assertEquals(true, configurationRecreatedActivity.onResume())

        val restoredAfterDestruction = ResumeRefreshGate(
            skipFirstResume = ResumeRefreshLifetime().hasResumed,
        )
        assertEquals(true, restoredAfterDestruction.onResume())
    }





}
