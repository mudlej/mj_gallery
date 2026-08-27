package com.mudlej.mjgallery.integration

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.snap
import com.mudlej.mjgallery.design.MjRootDestination
import com.mudlej.mjgallery.design.MjWindowWidthClass
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExport
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExportFailure
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExportFailureCode
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExportHandle
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExportReview
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticStore
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticStoreFailure
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticSummary
import com.mudlej.mjgallery.domain.diagnostics.ProcessRouteCategory
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SettingsCategory
import com.mudlej.mjgallery.domain.preferences.TimelineGridProfile
import com.mudlej.mjgallery.navigation.AboutKey
import com.mudlej.mjgallery.navigation.DiagnosticExportReviewKey
import com.mudlej.mjgallery.navigation.DiagnosticsKey
import com.mudlej.mjgallery.navigation.LicenseDetailsKey
import com.mudlej.mjgallery.navigation.LicensesKey
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.navigation.SettingsCategoryKey
import com.mudlej.mjgallery.navigation.SettingsKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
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
            SettingsCategoryKey(SettingsCategory.APPEARANCE) to ProcessRouteCategory.SETTINGS,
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
    fun `timeline grid profile uses compact below six hundred and expanded thereafter`() {
        assertEquals(
            TimelineGridProfile.COMPACT,
            resolveTimelineGridProfile(MjWindowWidthClass.COMPACT),
        )
        assertEquals(
            TimelineGridProfile.EXPANDED,
            resolveTimelineGridProfile(MjWindowWidthClass.MEDIUM),
        )
        assertEquals(
            TimelineGridProfile.EXPANDED,
            resolveTimelineGridProfile(MjWindowWidthClass.EXPANDED),
        )
    }

    @Test
    fun `escape pops one secondary route and never consumes a root escape`() {
        var pops = 0

        assertTrue(dispatchShellEscape(hasSecondaryRoute = true) { pops += 1 })
        assertEquals(1, pops)
        assertFalse(dispatchShellEscape(hasSecondaryRoute = false) { pops += 1 })
        assertEquals(1, pops)
    }


    @Test
    fun `shell routes atomically replace content without scale or timed fade`() {
        val transition = atomicShellRouteTransition()

        assertEquals(fadeIn(animationSpec = snap()), transition.targetContentEnter)
        assertEquals(fadeOut(animationSpec = snap()), transition.initialContentExit)
    }





    @Test
    fun `cancel discards a ready unpublished export but retains one already shared`() = runBlocking {
        val store = RecordingDiagnosticStore()
        val export = diagnosticExport("ready")

        assertTrue(discardUnpublishedDiagnosticExport(store, export, published = false))
        assertEquals(listOf(export), store.discarded)

        assertTrue(discardUnpublishedDiagnosticExport(store, export, published = true))
        assertEquals(listOf(export), store.discarded)

        store.failDiscard = true
        assertFalse(discardUnpublishedDiagnosticExport(store, diagnosticExport("failed"), published = false))
    }

    private fun diagnosticExport(handle: String) = DiagnosticExport(
        handle = DiagnosticExportHandle.create(handle).getOrNull()!!,
        createdAtEpochMillis = 1,
        expiresAtEpochMillis = Long.MAX_VALUE,
        byteCount = 1,
        eventCount = 0,
        review = DiagnosticExportReview,
    )

    private class RecordingDiagnosticStore : DiagnosticStore {
        override val summary: StateFlow<DiagnosticSummary> = MutableStateFlow(DiagnosticSummary.EMPTY)
        val discarded = mutableListOf<DiagnosticExport>()
        var failDiscard = false

        override suspend fun clear(): Either<DiagnosticStoreFailure, Unit> = error("Not used")

        override suspend fun createExport(): Either<DiagnosticExportFailure, DiagnosticExport> = error("Not used")

        override suspend fun discardExport(
            export: DiagnosticExport,
        ): Either<DiagnosticExportFailure, Unit> {
            if (failDiscard) {
                return DiagnosticExportFailure.Storage(
                    diagnosticId = DiagnosticId.create("discard-failure").getOrNull()!!,
                    code = DiagnosticExportFailureCode.WRITE_FAILED,
                ).left()
            }
            discarded += export
            return Unit.right()
        }
    }

}
