package com.mudlej.mjgallery.integration

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.SnapSpec
import com.mudlej.mjgallery.design.MjEffectMode
import com.mudlej.mjgallery.design.MjLayoutBounds
import com.mudlej.mjgallery.design.MjMotion
import androidx.compose.ui.unit.LayoutDirection
import com.mudlej.mjgallery.design.MjSafeInsets
import com.mudlej.mjgallery.design.MjRootDestination
import com.mudlej.mjgallery.design.resolveMjNavigationLayout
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
import com.mudlej.mjgallery.navigation.AboutKey
import com.mudlej.mjgallery.navigation.DiagnosticExportReviewKey
import com.mudlej.mjgallery.navigation.DiagnosticsKey
import com.mudlej.mjgallery.navigation.LicenseDetailsKey
import com.mudlej.mjgallery.navigation.LicensesKey
import com.mudlej.mjgallery.navigation.RootKey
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
            SettingsKey() to ProcessRouteCategory.SETTINGS,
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
    fun `escape pops one secondary route and never consumes a root escape`() {
        var pops = 0

        assertTrue(dispatchShellEscape(hasSecondaryRoute = true) { pops += 1 })
        assertEquals(1, pops)
        assertFalse(dispatchShellEscape(hasSecondaryRoute = false) { pops += 1 })
        assertEquals(1, pops)
    }

    @Test
    fun `any platform visual-media grant is real access`() {
        assertFalse(hasVisualMediaAccess(imagesGranted = false, videosGranted = false, selectedGranted = false))
        assertTrue(hasVisualMediaAccess(imagesGranted = true, videosGranted = false, selectedGranted = false))
        assertTrue(hasVisualMediaAccess(imagesGranted = false, videosGranted = true, selectedGranted = false))
        assertTrue(hasVisualMediaAccess(imagesGranted = false, videosGranted = false, selectedGranted = true))
    }

    @Test
    fun `live selection requires supported performant accessible sampling and otherwise frosts`() {
        val capable = LiveEffectPolicyInputs(
            platformSupported = true,
            hardwareAccelerated = true,
            powerSaveEnabled = false,
            highContrastEnabled = false,
            frameBudgetMet = true,
        )
        assertEquals(
            NavigationEffectPresentation.LIVE_SAMPLED,
            resolveNavigationEffectPresentation(MjEffectMode.LIVE, capable, sampleAvailable = true),
        )
        assertEquals(
            NavigationEffectPresentation.FROSTED,
            resolveNavigationEffectPresentation(MjEffectMode.FROSTED, capable, sampleAvailable = true),
        )
        assertEquals(
            NavigationEffectPresentation.FROSTED,
            resolveNavigationEffectPresentation(MjEffectMode.LIVE, capable, sampleAvailable = false),
        )
        assertEquals(
            NavigationEffectPresentation.FROSTED,
            resolveNavigationEffectPresentation(MjEffectMode.LIVE, capable.copy(powerSaveEnabled = true), true),
        )
        assertEquals(
            NavigationEffectPresentation.FROSTED,
            resolveNavigationEffectPresentation(MjEffectMode.LIVE, capable.copy(highContrastEnabled = true), true),
        )
        assertEquals(
            NavigationEffectPresentation.FROSTED,
            resolveNavigationEffectPresentation(MjEffectMode.LIVE, capable.copy(frameBudgetMet = false), true),
        )
        assertEquals(
            NavigationEffectPresentation.FROSTED,
            resolveNavigationEffectPresentation(MjEffectMode.LIVE, capable.copy(hardwareAccelerated = false), true),
        )
        assertEquals(
            NavigationEffectPresentation.FROSTED,
            resolveNavigationEffectPresentation(MjEffectMode.LIVE, capable.copy(platformSupported = false), true),
        )
    }

    @Test
    fun `live and frosted presentation share the exact navigation bounds`() {
        val decision = resolveMjNavigationLayout(
            widthDp = 700f,
            heightDp = 900f,
            fontScale = 1f,
            layoutDirection = LayoutDirection.Ltr,
            safeInsets = MjSafeInsets(8f, 24f, 8f, 16f),
            hinge = null,
        )
        val capable = LiveEffectPolicyInputs(true, true, false, false, true)

        assertEquals(
            NavigationEffectPresentation.LIVE_SAMPLED,
            resolveNavigationEffectPresentation(MjEffectMode.LIVE, capable, sampleAvailable = true),
        )
        assertEquals(
            NavigationEffectPresentation.FROSTED,
            resolveNavigationEffectPresentation(MjEffectMode.FROSTED, capable, sampleAvailable = true),
        )
        assertEquals(
            decision.navigationBounds,
            resolveMjNavigationLayout(
                widthDp = 700f,
                heightDp = 900f,
                fontScale = 1f,
                layoutDirection = LayoutDirection.Ltr,
                safeInsets = MjSafeInsets(8f, 24f, 8f, 16f),
                hinge = null,
            ).navigationBounds,
        )
    }

    @Test
    fun `shell root content uses explicit contracted fade-through and zero-motion snap`() {
        val fadeThrough = rootContentFadeThrough(enabled = true)

        assertNotEquals(EnterTransition.None, fadeThrough.targetContentEnter)
        assertNotEquals(ExitTransition.None, fadeThrough.initialContentExit)
        assertTrue(MjMotion.ContentFadeDurationMillis in 160..200)
        assertTrue(
            MjMotion.contentSpec<Float>(false, MjMotion.ContentFadePhase.OUTGOING) is SnapSpec<*>,
        )
        assertTrue(
            MjMotion.contentSpec<Float>(false, MjMotion.ContentFadePhase.INCOMING) is SnapSpec<*>,
        )
    }

    @Test
    fun `out of order callback from old bounds cannot overwrite latest sample`() {
        val boundsOwner = BackdropSampleBoundsOwner()
        val navigationBounds = MjLayoutBounds(12f, 708f, 348f, 788f)
        val firstSourceBounds = MjLayoutBounds(12f, 616f, 348f, 696f)
        val latestSourceBounds = MjLayoutBounds(12f, 592f, 348f, 672f)
        var publishedSample: String? = null

        fun fakePixelCopyRequest(sample: String): () -> Unit {
            val requestGeneration = boundsOwner.generation
            return {
                if (boundsOwner.owns(requestGeneration)) {
                    publishedSample = sample
                }
            }
        }

        assertTrue(boundsOwner.update(navigationBounds, firstSourceBounds, density = 1f))
        val oldBoundsCallback = fakePixelCopyRequest("old bounds")
        assertFalse(boundsOwner.update(navigationBounds, firstSourceBounds, density = 1f))
        assertTrue(boundsOwner.update(navigationBounds, latestSourceBounds, density = 1f))
        val latestBoundsCallback = fakePixelCopyRequest("latest bounds")

        latestBoundsCallback()
        oldBoundsCallback()

        assertEquals("latest bounds", publishedSample)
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
