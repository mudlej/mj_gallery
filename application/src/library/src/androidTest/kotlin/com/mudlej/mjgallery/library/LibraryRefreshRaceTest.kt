package com.mudlej.mjgallery.library

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LibraryRefreshRaceTest {
    private lateinit var fixture: LibraryCoordinatorFixture
    private val dao get() = fixture.database.libraryDao()
    private val store get() = fixture.mediaStore
    private val coordinator get() = fixture.coordinator

    @Before fun setUp() { fixture = LibraryCoordinatorFixture() }
    @After fun tearDown() = fixture.close()

    @Test
    fun permissionLossGatesProjectionBeforeBlockedSiblingCompletes() = blockedSibling {
        fixture.permission.scope = DENIED
    }

    @Test
    fun versionChangeGatesProjectionBeforeBlockedSiblingCompletes() = blockedSibling {
        store.fence = store.fence.withFence("card", "recycled", 1)
    }

    @Test
    fun generationRegressionGatesProjectionBeforeBlockedSiblingCompletes() = blockedSibling {
        store.fence = store.fence.withFence("card", "v1", 0)
    }

    @Test
    fun ejectGatesAbsentVolumeBeforeBlockedSiblingCompletes() = blockedSibling(
        remainingCount = 1,
    ) {
        fixture.volumes.names = setOf("external_primary")
    }

    @Test
    fun failedQueryGatesPermissionLossBeforeBlockedSiblingCompletes() = blockedSibling(
        failedQuery = true,
    ) {
        fixture.permission.scope = DENIED
    }

    @Test
    fun ordinaryGenerationAdvanceKeepsCompatibleProjectionVisible() = runTest {
        seed()
        val before = coordinator.state.value as LibraryState.Ready
        val states = mutableListOf<LibraryState>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            coordinator.state.collect { states += it }
        }
        val siblingStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val changed = CompletableDeferred<Unit>()
        store.beforeCanonical = { volume, _ ->
            if (volume == "external_primary") {
                siblingStarted.complete(Unit)
                release.await()
            } else {
                siblingStarted.await()
            }
        }
        store.afterCanonical = { volume ->
            if (volume == "card" && !changed.isCompleted) {
                store.fence = store.fence.withFence("card", "v1", 2)
                changed.complete(Unit)
            }
        }
        val refresh = launch { coordinator.refreshForTest(RefreshTrigger.RESUME) }
        try {
            changed.await()
            assertEquals(before.copy(refreshing = true), coordinator.state.value)
            assertEquals(2, dao.timelineCount())
            release.complete(Unit)
            refresh.join()
            assertEquals(before, coordinator.state.value)
            assertTrue(states.all { it is LibraryState.Ready && it.presentationRevision == before.presentationRevision })
            assertEquals(1, store.snapshotCalls)
        } finally {
            release.complete(Unit)
            refresh.cancelAndJoin()
            collector.cancelAndJoin()
        }
    }

    @Test
    fun cancellationAfterVersionChangeDoesNotRepublishCachedIdentity() = runTest {
        seed()
        val started = CompletableDeferred<Unit>()
        store.beforeCanonical = { _, _ ->
            started.complete(Unit)
            CompletableDeferred<Unit>().await()
        }
        val refresh = launch { coordinator.refreshForTest(RefreshTrigger.RESUME) }
        started.await()
        store.fence = store.fence.withFence("card", "recycled", 1)

        refresh.cancelAndJoin()

        assertFalse(coordinator.state.value is LibraryState.Ready)
        assertEquals(0, dao.timelineCount())
        assertEquals("v1", dao.checkpoint("card")?.opaqueVersion)
        assertEquals(1L, dao.checkpoint("card")?.durableGeneration)
        assertNoStaging()
    }

    @Test
    fun cancellationWithUnavailableFenceDoesNotRepublishUnvalidatedIdentity() = runTest {
        seed()
        val started = CompletableDeferred<Unit>()
        store.beforeCanonical = { _, _ ->
            started.complete(Unit)
            CompletableDeferred<Unit>().await()
        }
        val refresh = launch { coordinator.refreshForTest(RefreshTrigger.RESUME) }
        started.await()
        store.fenceFailure = MediaStoreFailure.ProviderUnavailable("card")
        refresh.cancelAndJoin()
        assertFalse(coordinator.state.value is LibraryState.Ready)
        assertEquals(0, dao.timelineCount())
        assertNoStaging()
    }

    @Test
    fun observerCancellationDuringRetryRetainsEarlierAttemptFailure() = runTest {
        seed()
        store.canonicalFailureVolumes += "card"
        val retryStarted = CompletableDeferred<Unit>()
        val drainStarted = CompletableDeferred<Unit>()
        var cardRuns = 0
        var primaryRuns = 0
        store.beforeCanonical = { volume, _ ->
            if (volume == "card") {
                when (++cardRuns) {
                    1 -> Unit
                    2 -> {
                        store.canonicalFailureVolumes.clear()
                        retryStarted.complete(Unit)
                        CompletableDeferred<Unit>().await()
                    }
                    else -> {
                        drainStarted.complete(Unit)
                        CompletableDeferred<Unit>().await()
                    }
                }
            }
        }
        store.afterCanonical = { volume ->
            if (volume == "external_primary" && ++primaryRuns == 1) {
                store.fenceFailure = MediaStoreFailure.StaleSnapshot(volume)
                store.beforeFence = { _ -> store.beforeFence = { _ -> store.fenceFailure = null } }
            }
        }
        try {
            coordinator.start(backgroundScope)
            retryStarted.await()
            fixture.invalidations.emit(LibraryInvalidation.Collection("card", MediaKind.VIDEO))
            drainStarted.await()
            val ready = coordinator.state.value as LibraryState.Ready
            assertTrue(ready.refreshFailed)
            assertFalse(ready.refreshing)
            assertEquals(1L, ready.presentationRevision)
            assertEquals(2, dao.timelineCount())
            assertNoStaging()
        } finally {
            backgroundScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun cancellationRetainsFailureHandedFromInvalidationBatch() = runTest {
        seed()
        coordinator.start(backgroundScope)
        backgroundScope.coroutineContext.job.children.toList().joinAll()
        store.canonicalFailureVolumes += "card"
        var cardRuns = 0
        var primaryRuns = 0
        val retryStarted = CompletableDeferred<Unit>()
        store.beforeCanonical = { volume, _ ->
            if (volume == "card" && ++cardRuns == 2) {
                store.canonicalFailureVolumes.clear()
                retryStarted.complete(Unit)
                CompletableDeferred<Unit>().await()
            }
        }
        store.afterCanonical = { volume ->
            if (volume == "external_primary" && ++primaryRuns == 1) {
                store.fence = store.fence.withFence(volume, "v1", 2)
            }
        }
        try {
            fixture.invalidations.emit(LibraryInvalidation.Collection("card", MediaKind.VIDEO))
            fixture.invalidations.emit(LibraryInvalidation.Collection("external_primary", MediaKind.IMAGE))
            retryStarted.await()
            backgroundScope.coroutineContext.job.cancelAndJoin()
            val ready = coordinator.state.value as LibraryState.Ready
            assertTrue(ready.refreshFailed)
            assertFalse(ready.refreshing)
            assertEquals(1L, ready.presentationRevision)
            assertNoStaging()
        } finally {
            backgroundScope.coroutineContext.job.cancelAndJoin()
        }
    }

    private fun blockedSibling(
        remainingCount: Int = 0,
        failedQuery: Boolean = false,
        changeAuthority: () -> Unit,
    ) = runTest {
        seed()
        val siblingStarted = CompletableDeferred<Unit>()
        val siblingReleased = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val changed = CompletableDeferred<Unit>()
        store.beforeFence = { volumes ->
            if (changed.isCompleted && !release.isCompleted) {
                assertFalse("Known loss must not re-query the blocked sibling", "external_primary" in volumes)
            }
        }
        store.beforeCanonical = { volume, _ ->
            if (volume == "external_primary") {
                siblingStarted.complete(Unit)
                release.await()
                siblingReleased.complete(Unit)
            } else {
                siblingStarted.await()
                if (failedQuery) {
                    changeAuthority()
                    store.canonicalFailureVolumes += volume
                    changed.complete(Unit)
                }
            }
        }
        store.afterCanonical = { volume ->
            if (volume == "card") {
                changeAuthority()
                changed.complete(Unit)
            }
        }
        val refresh = launch { coordinator.refreshForTest(RefreshTrigger.RESUME) }
        try {
            changed.await()
            awaitCondition {
                dao.timelineCount() == remainingCount && if (remainingCount == 0) {
                    coordinator.state.value !is LibraryState.Ready
                } else {
                    (coordinator.state.value as? LibraryState.Ready)?.itemCount == remainingCount
                }
            }
            assertFalse(siblingReleased.isCompleted)
            assertFalse(release.isCompleted)
            assertEquals(1L, dao.checkpoint("card")?.durableGeneration)
            assertEquals(1, store.snapshotCalls)
        } finally {
            release.complete(Unit)
            refresh.cancelAndJoin()
        }
        assertNoStaging()
    }

    private suspend fun seed() {
        store.rows = listOf(
            row("external_primary", MediaKind.IMAGE, 1),
            row("card", MediaKind.VIDEO, 2),
        )
        coordinator.refreshForTest()
    }

    private fun assertNoStaging() {
        fixture.database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM reconcile_staging").use {
            check(it.moveToFirst())
            assertEquals(0, it.getInt(0))
        }
    }
}
