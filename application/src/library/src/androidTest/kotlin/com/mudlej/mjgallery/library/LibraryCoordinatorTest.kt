package com.mudlej.mjgallery.library

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.LibraryDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LibraryCoordinatorTest {
    private lateinit var fixture: LibraryCoordinatorFixture
    private val database get() = fixture.database
    private val permission get() = fixture.permission
    private val volumes get() = fixture.volumes
    private val invalidations get() = fixture.invalidations
    private val mediaStore get() = fixture.mediaStore
    private val coordinator get() = fixture.coordinator

    @Before
    fun setUp() {
        fixture = LibraryCoordinatorFixture()
    }

    @After fun close() = fixture.close()

    @Test
    fun bothDeniedMakesNoProviderQuery() = runTest {
        permission.scope = DENIED
        coordinator.refreshForTest()
        assertEquals(0, mediaStore.snapshotCalls)
        assertTrue(coordinator.state.value is LibraryState.Denied)
        assertEquals(0, database.libraryDao().timelineCount())
        assertPresentation(1, 0, AccessPhase.READY, DENIED)
    }

    @Test
    fun selectedAndMixedSnapshotsUseEveryVolumeAndOnlyGrantedKinds() = runTest {
        permission.scope = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.DENIED)
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 2))
        coordinator.refreshForTest()
        assertEquals(setOf("external_primary", "card"), mediaStore.lastVolumes)
        assertEquals(permission.scope, mediaStore.lastScope)
        assertEquals(1, database.libraryDao().timelineCount())
        assertPresentation(1, 1, AccessPhase.READY, permission.scope)

        permission.scope = MediaAccessScope(MediaGrant.FULL, MediaGrant.SELECTED)
        mediaStore.rows = listOf(
            row("external_primary", MediaKind.IMAGE, 3),
            row("card", MediaKind.VIDEO, 4),
        )
        coordinator.refreshForTest()
        assertEquals(2, database.libraryDao().timelineCount())
    }

    @Test
    fun selectedReselectionRemovesNoLongerAccessibleKeys() = runTest {
        permission.scope = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED)
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 1), row("card", MediaKind.VIDEO, 2))
        coordinator.refreshForTest()
        assertEquals(2, database.libraryDao().timelineCount())

        mediaStore.rows = listOf(row("card", MediaKind.VIDEO, 2))
        coordinator.refreshForTest(RefreshTrigger.PERMISSION_RESULT)
        assertEquals(listOf(2L), database.libraryDao().mediaRowsForTest().map { it.mediaStoreId })
    }

    @Test
    fun selectedReselectionDuringRefreshCoalescesAnAuthoritativeFollowUp() = runTest {
        permission.scope = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED)
        mediaStore.rows = listOf(
            row("external_primary", MediaKind.IMAGE, 1),
            row("card", MediaKind.VIDEO, 2),
        )
        val firstSnapshotStarted = CompletableDeferred<Unit>()
        val finishFirstSnapshot = CompletableDeferred<Unit>()
        mediaStore.beforeSnapshot = { call ->
            if (call == 1) {
                firstSnapshotStarted.complete(Unit)
                finishFirstSnapshot.await()
            }
        }

        coordinator.start(this)
        firstSnapshotStarted.await()
        mediaStore.rows = listOf(row("card", MediaKind.VIDEO, 2))
        coordinator.requestRefresh(RefreshTrigger.PERMISSION_RESULT)
        coordinator.requestRefresh(RefreshTrigger.RESUME)
        finishFirstSnapshot.complete(Unit)
        coordinator.state.first { it is LibraryState.Ready && it.itemCount == 1 }

        assertEquals(2, mediaStore.snapshotCalls)
        assertEquals(listOf(2L), database.libraryDao().mediaRowsForTest().map { it.mediaStoreId })
        assertEquals(1, (coordinator.state.value as LibraryState.Ready).itemCount)
    }

    @Test
    fun providerFailureNeverPublishesAndRetryCanPublishEmpty() = runTest {
        mediaStore.failure = MediaStoreFailure.QueryUnavailable("external_primary", MediaKind.IMAGE)
        coordinator.refreshForTest()
        assertTrue(coordinator.state.value is LibraryState.Unavailable)
        assertEquals(0, database.libraryDao().timelineCount())
        assertPresentation(1, 0, AccessPhase.UNAVAILABLE, FULL)
        assertEquals(false, database.libraryDao().accessState()?.albumMetadataReady)

        mediaStore.failure = null
        mediaStore.rows = emptyList()
        coordinator.refreshForTest(RefreshTrigger.RETRY)
        val ready = coordinator.state.value as LibraryState.Ready
        assertEquals(0, ready.itemCount)
    }

    @Test
    fun unchangedFullAccessPublishesCachedProjectionBeforeProviderCompletes() = runTest {
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 7))
        coordinator.refreshForTest()

        val providerStarted = CompletableDeferred<Unit>()
        val releaseProvider = CompletableDeferred<Unit>()
        val blockedProvider = FakeMediaStore().apply {
            rows = listOf(row("external_primary", MediaKind.IMAGE, 7))
            fence = fence
                .withFence("external_primary", "v1", 2)
                .withFence("card", "v1", 2)
            beforeCanonical = { _, _ ->
                providerStarted.complete(Unit)
                releaseProvider.await()
            }
        }
        val recreated = LibraryCoordinator(
            permission,
            volumes,
            blockedProvider,
            invalidations,
            database.libraryDao(),
            fixture.gates,
        )

        recreated.start(this)
        providerStarted.await()
        val cachedReady = recreated.state.value as LibraryState.Ready
        assertEquals(FULL, cachedReady.scope)
        assertEquals(1, cachedReady.itemCount)
        assertTrue(cachedReady.refreshing)
        assertEquals(1, database.libraryDao().timelineCount())
        releaseProvider.complete(Unit)
        awaitCondition {
            database.libraryDao().checkpoint("external_primary")?.durableGeneration == 2L
        }
        assertPresentation(1, 1, AccessPhase.READY, FULL)
    }

    @Test
    fun cachedProjectionDoesNotBlockExactPublicationBehindBackgroundScan() = runTest {
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 1))
        coordinator.refreshForTest()

        val providerStarted = CompletableDeferred<Unit>()
        val releaseProvider = CompletableDeferred<Unit>()
        val refreshingStore = FakeMediaStore().apply {
            rows = listOf(row("external_primary", MediaKind.IMAGE, 1))
            fence = fence
                .withFence("external_primary", "v1", 2)
                .withFence("card", "v1", 2)
            beforeCanonical = { _, call ->
                if (call == 1) {
                    providerStarted.complete(Unit)
                    releaseProvider.await()
                }
            }
        }
        val recreated = LibraryCoordinator(
            permission,
            volumes,
            refreshingStore,
            invalidations,
            database.libraryDao(),
            fixture.gates,
        )

        try {
            recreated.start(this)
            providerStarted.await()
            assertEquals(1, (recreated.state.value as LibraryState.Ready).itemCount)

            refreshingStore.rows = listOf(
                row("external_primary", MediaKind.IMAGE, 1),
                row("external_primary", MediaKind.IMAGE, 2).copy(generationModified = 2),
            )
            invalidations.emit(
                LibraryInvalidation.Exact(key("external_primary", MediaKind.IMAGE, 2)),
            )

            awaitCondition {
                database.libraryDao().timelineCount() == 2 &&
                    (recreated.state.value as? LibraryState.Ready)?.itemCount == 2
            }
        } finally {
            releaseProvider.complete(Unit)
        }
        awaitCondition { refreshingStore.canonicalCalls >= 3 }
        assertEquals(0, refreshingStore.snapshotCalls)
    }

    @Test
    fun unchangedScopeFailureKeepsNonEmptyProjectionVisibleWithRetryState() = runTest {
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 7))
        coordinator.refreshForTest()
        mediaStore.failure = MediaStoreFailure.QueryUnavailable("external_primary", MediaKind.IMAGE)

        coordinator.refreshForTest(RefreshTrigger.RESUME)

        val failedReady = coordinator.state.value as LibraryState.Ready
        assertEquals(FULL, failedReady.scope)
        assertEquals(1, failedReady.itemCount)
        assertTrue(failedReady.refreshFailed)
        assertEquals(1, database.libraryDao().timelineCount())
    }

    @Test
    fun accessChangeGatesPriorRowsBeforeReplacementProviderCompletes() = runTest {
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 7))
        coordinator.refreshForTest()
        permission.scope = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.DENIED)
        val providerStarted = CompletableDeferred<Unit>()
        val releaseProvider = CompletableDeferred<Unit>()
        mediaStore.beforeSnapshot = { call ->
            if (call == 2) {
                providerStarted.complete(Unit)
                releaseProvider.await()
            }
        }

        val refresh = launch { coordinator.refreshForTest(RefreshTrigger.RESUME) }
        providerStarted.await()
        assertEquals(LibraryState.Bootstrapping, coordinator.state.value)
        assertEquals(0, database.libraryDao().timelineCount())
        releaseProvider.complete(Unit)
        refresh.join()
    }

    @Test
    fun ejectionGatesOnlyAbsentVolumeBeforeBackgroundProviderCompletes() = runTest {
        mediaStore.rows = listOf(
            row("external_primary", MediaKind.IMAGE, 1),
            row("card", MediaKind.IMAGE, 2),
        )
        coordinator.refreshForTest()
        volumes.names = setOf("external_primary")
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 1))
        val providerStarted = CompletableDeferred<Unit>()
        val releaseProvider = CompletableDeferred<Unit>()
        mediaStore.beforeCanonical = { _, _ ->
            providerStarted.complete(Unit)
            releaseProvider.await()
        }

        val refresh = launch { coordinator.refreshForTest(RefreshTrigger.RESUME) }
        providerStarted.await()
        val ejectedReady = coordinator.state.value as LibraryState.Ready
        assertEquals(FULL, ejectedReady.scope)
        assertEquals(1, ejectedReady.itemCount)
        assertEquals(1, database.libraryDao().timelineCount())
        releaseProvider.complete(Unit)
        refresh.join()
    }

    @Test
    fun scopeOrFenceChangeCannotPublishCandidate() = runTest {
        mediaStore.onSnapshot = { permission.scope = DENIED }
        mediaStore.failureOnSecondSnapshot = true
        coordinator.refreshForTest()
        assertTrue(coordinator.state.value is LibraryState.Denied || coordinator.state.value is LibraryState.Unavailable)
        assertEquals(0, database.libraryDao().timelineCount())
    }

    @Test
    fun versionChangeRetriesOnceAndNeverPublishesAStaleCandidate() = runTest {
        mediaStore.failure = MediaStoreFailure.StaleSnapshot("external_primary")
        coordinator.refreshForTest()
        assertEquals(2, mediaStore.snapshotCalls)
        assertTrue(coordinator.state.value is LibraryState.Unavailable)
        assertEquals(0, database.libraryDao().timelineCount())
    }

    @Test
    fun processRecreationDiscardsAnUnpublishedStagingRun() = runTest {
        val dao = database.libraryDao()
        val abandonedEpoch = dao.beginScopeReplacement(FULL)
        dao.insertStaging(
            listOf(
                ReconcileStagingEntity(
                    runId = "abandoned",
                    volumeName = "external_primary",
                    kind = MediaKind.IMAGE,
                    mediaStoreId = 42,
                    displayName = "42",
                    mimeType = "image/jpeg",
                    width = 1,
                    height = 1,
                    durationMillis = 0,
                    timelineInstant = 1,
                    dateAdded = 1,
                    generationModified = 1,
                    size = 1,
                    candidateAccessEpoch = abandonedEpoch,
                ),
            ),
        )
        assertEquals(1, dao.stagingCountForTest("abandoned"))
        coordinator.refreshForTest(RefreshTrigger.PROCESS_START)
        assertEquals(0, dao.stagingCountForTest("abandoned"))
    }

    @Test
    fun cancellationDiscardsCandidateAndNeverPublishes() = runTest {
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 8))
        mediaStore.cancelAfterStage = true
        var cancelled = false
        try {
            coordinator.refreshForTest()
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertEquals(0, database.libraryDao().timelineCount())
        assertEquals(false, database.libraryDao().accessState()?.albumMetadataReady)
    }

    @Test
    fun relativePathAndSearchNameFlowThroughFullCanonicalAndExactPublication() = runTest {
        mediaStore.rows = listOf(
            row("external_primary", MediaKind.IMAGE, 1).copy(relativePath = "Pictures/Full/", displayName = "Été.JPG"),
        )
        coordinator.start(this)
        coordinator.state.first { it is LibraryState.Ready && it.itemCount == 1 }
        assertEquals("Pictures/Full/", database.libraryDao().mediaRowsForTest().single().relativePath)
        assertEquals("ete.jpg", database.libraryDao().mediaRowsForTest().single().displayNameSearch)
        assertTrue(requireNotNull(database.libraryDao().accessState()).albumMetadataReady)

        mediaStore.rows = listOf(
            row("external_primary", MediaKind.IMAGE, 1).copy(
                relativePath = "Pictures/Canonical/",
                generationModified = 2,
                displayName = "İSTANBUL.jpg",
            ),
        )
        mediaStore.fence = mediaStore.fence.withFence("external_primary", "v1", 2)
        invalidations.emit(LibraryInvalidation.Collection("external_primary", MediaKind.IMAGE))
        awaitCondition {
            database.libraryDao().mediaRowsForTest().single().relativePath == "Pictures/Canonical/"
        }
        assertEquals("istanbul.jpg", database.libraryDao().mediaRowsForTest().single().displayNameSearch)

        mediaStore.rows = listOf(
            row("external_primary", MediaKind.IMAGE, 1).copy(
                relativePath = "Pictures/Exact/",
                generationModified = 3,
                displayName = "أحمد.jpg",
            ),
        )
        mediaStore.fence = mediaStore.fence.withFence("external_primary", "v1", 3)
        invalidations.emit(LibraryInvalidation.Exact(key("external_primary", MediaKind.IMAGE, 1)))
        awaitCondition {
            database.libraryDao().mediaRowsForTest().single().relativePath == "Pictures/Exact/"
        }
        assertEquals("احمد.jpg", database.libraryDao().mediaRowsForTest().single().displayNameSearch)
        assertTrue(mediaStore.exactCalls > 0)
        assertTrue(mediaStore.canonicalCalls > 0)
    }

    @Test
    fun exactInsertPublishesBeforeBlockedCanonicalSweepCompletes() = runTest {
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 1))
        coordinator.start(this)
        coordinator.state.first { it is LibraryState.Ready && it.itemCount == 1 }

        mediaStore.rows = listOf(
            row("external_primary", MediaKind.IMAGE, 1),
            row("external_primary", MediaKind.IMAGE, 2).copy(generationModified = 2),
        )
        mediaStore.fence = mediaStore.fence.withFence("external_primary", "v1", 2)
        val canonicalStarted = CompletableDeferred<Unit>()
        val releaseCanonical = CompletableDeferred<Unit>()
        mediaStore.beforeCanonical = { volumeName, call ->
            if (volumeName == "external_primary" && call == 1) {
                canonicalStarted.complete(Unit)
                releaseCanonical.await()
            }
        }

        invalidations.emit(LibraryInvalidation.Exact(key("external_primary", MediaKind.IMAGE, 2)))
        canonicalStarted.await()
        assertEquals(
            listOf(2L, 1L),
            database.libraryDao().mediaRowsForTest().map { it.mediaStoreId },
        )
        assertPresentation(2, 2, AccessPhase.READY, FULL)
        releaseCanonical.complete(Unit)
        awaitCondition {
            database.libraryDao().checkpoint("external_primary")?.durableGeneration == 2L
        }
        assertPresentation(2, 2, AccessPhase.READY, FULL)
    }

    @Test
    fun exactDisappearanceRemovesKeyAndCanonicalSweepClosesDeletion() = runTest {
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 1))
        coordinator.start(this)
        coordinator.state.first { it is LibraryState.Ready && it.itemCount == 1 }
        mediaStore.rows = emptyList()
        mediaStore.fence = mediaStore.fence.withFence("external_primary", "v1", 2)

        invalidations.emit(LibraryInvalidation.Exact(key("external_primary", MediaKind.IMAGE, 1)))
        awaitCondition {
            database.libraryDao().checkpoint("external_primary")?.durableGeneration == 2L
        }

        assertEquals(1, mediaStore.exactCalls)
        assertEquals(1, mediaStore.canonicalCalls)
        assertEquals(0, database.libraryDao().timelineCount())
        assertEquals(2L, database.libraryDao().checkpoint("external_primary")?.durableGeneration)
        assertPresentation(2, 0, AccessPhase.READY, FULL)
    }

    @Test
    fun duplicateCollectionStormCoalescesAndCallbackDuringDrainRunsAnotherPass() = runTest {
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 1))
        coordinator.start(this)
        coordinator.state.first { it is LibraryState.Ready }
        mediaStore.fence = mediaStore.fence.withFence("external_primary", "v1", 2)
        repeat(50) {
            invalidations.emit(
                LibraryInvalidation.Collection("external_primary", MediaKind.IMAGE),
            )
        }
        awaitCondition { mediaStore.canonicalCalls == 1 }
        assertEquals(1, mediaStore.canonicalCalls)

        val canonicalStarted = CompletableDeferred<Unit>()
        val releaseCanonical = CompletableDeferred<Unit>()
        mediaStore.beforeCanonical = { volumeName, call ->
            if (volumeName == "external_primary" && call == 2) {
                canonicalStarted.complete(Unit)
                releaseCanonical.await()
            }
        }
        mediaStore.fence = mediaStore.fence.withFence("external_primary", "v1", 3)
        invalidations.emit(LibraryInvalidation.Collection("external_primary", MediaKind.IMAGE))
        canonicalStarted.await()
        invalidations.emit(LibraryInvalidation.Collection("external_primary", MediaKind.IMAGE))
        releaseCanonical.complete(Unit)
        awaitCondition { mediaStore.canonicalCalls == 3 }
        assertEquals(3, mediaStore.canonicalCalls)
    }

    @Test
    fun versionChangeUsesBlockingReplacementBeforePublishingNewRows() = runTest {
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 1))
        coordinator.start(this)
        coordinator.state.first { it is LibraryState.Ready }
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 2))
        mediaStore.fence = mediaStore.fence.withFence("external_primary", "v2", 1)

        invalidations.emit(LibraryInvalidation.Collection("external_primary", MediaKind.IMAGE))
        awaitCondition {
            (coordinator.state.value as? LibraryState.Ready)?.presentationRevision == 3L
        }

        assertEquals(2, mediaStore.snapshotCalls)
        assertEquals(
            listOf(2L),
            database.libraryDao().mediaRowsForTest()
                .filter { it.volumeName == "external_primary" }
                .map { it.mediaStoreId },
        )
        assertEquals("v2", database.libraryDao().checkpoint("external_primary")?.opaqueVersion)
        assertPresentation(3, 1, AccessPhase.READY, FULL)
    }

    @Test
    fun volumeChangeImmediatelyGatesEjectedRowsAndUpdatesRegistrations() = runTest {
        mediaStore.rows = listOf(
            row("external_primary", MediaKind.IMAGE, 1),
            row("card", MediaKind.IMAGE, 2),
        )
        coordinator.start(this)
        coordinator.state.first { it is LibraryState.Ready && it.itemCount == 2 }
        volumes.names = setOf("external_primary")

        invalidations.emit(LibraryInvalidation.VolumesChanged)
        awaitCondition {
            invalidations.registrations == FULL to setOf("external_primary")
        }

        assertEquals(FULL to setOf("external_primary"), invalidations.registrations)
        assertEquals(1, database.libraryDao().timelineCount())
        assertEquals(false, database.libraryDao().checkpoint("card")?.mounted)
        assertPresentation(2, 1, AccessPhase.READY, FULL)
        val fullCallsBeforeRemount = mediaStore.snapshotCalls
        volumes.names = setOf("external_primary", "card")
        invalidations.emit(LibraryInvalidation.VolumesChanged)
        awaitCondition {
            database.libraryDao().checkpoint("card")?.mounted == true &&
                invalidations.registrations == FULL to setOf("external_primary", "card") &&
                database.timelineDao().presentationSnapshot()?.itemCount == 2
        }
        assertEquals(fullCallsBeforeRemount + 1, mediaStore.snapshotCalls)
        assertPresentation(4, 2, AccessPhase.READY, FULL)
    }


    @Test
    fun volumeFailuresAreIsolatedAndCancellationNeverAdvancesCheckpoint() = runTest {
        mediaStore.rows = listOf(
            row("external_primary", MediaKind.IMAGE, 1),
            row("card", MediaKind.IMAGE, 2),
        )
        coordinator.start(this)
        coordinator.state.first { it is LibraryState.Ready && it.itemCount == 2 }
        mediaStore.rows = mediaStore.rows + row(
            "external_primary",
            MediaKind.IMAGE,
            3,
        ).copy(generationModified = 2)
        mediaStore.fence = mediaStore.fence
            .withFence("external_primary", "v1", 2)
            .withFence("card", "v1", 2)
        mediaStore.canonicalFailureVolumes += "card"

        invalidations.emit(LibraryInvalidation.Collection("card", MediaKind.IMAGE))
        invalidations.emit(LibraryInvalidation.Collection("external_primary", MediaKind.IMAGE))
        awaitCondition {
            database.libraryDao().checkpoint("external_primary")?.durableGeneration == 2L
        }
        assertEquals(2L, database.libraryDao().checkpoint("external_primary")?.durableGeneration)
        assertEquals(1L, database.libraryDao().checkpoint("card")?.durableGeneration)
        assertTrue(database.libraryDao().mediaRowsForTest().any { it.mediaStoreId == 3L })

        mediaStore.cancelCanonicalVolumes += "external_primary"
        mediaStore.fence = mediaStore.fence.withFence("external_primary", "v1", 3)
        val callsBeforeCancellation = mediaStore.canonicalCalls
        invalidations.emit(
            LibraryInvalidation.Collection("external_primary", MediaKind.IMAGE),
        )
        awaitCondition { mediaStore.canonicalCalls > callsBeforeCancellation }
        assertEquals(2L, database.libraryDao().checkpoint("external_primary")?.durableGeneration)
    }

    private suspend fun assertPresentation(
        revision: Long,
        itemCount: Int,
        phase: AccessPhase,
        scope: MediaAccessScope,
    ) {
        fixture.assertPresentation(revision, itemCount, phase, scope)
    }
}
