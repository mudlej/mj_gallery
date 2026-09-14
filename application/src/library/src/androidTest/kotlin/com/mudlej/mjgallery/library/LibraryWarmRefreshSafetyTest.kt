package com.mudlej.mjgallery.library

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryWarmRefreshSafetyTest {
    private lateinit var fixture: LibraryCoordinatorFixture
    private val dao get() = fixture.database.libraryDao()
    private val store get() = fixture.mediaStore
    private val coordinator get() = fixture.coordinator

    @Before fun setUp() { fixture = LibraryCoordinatorFixture() }
    @After fun tearDown() = fixture.close()

    @Test
    fun opaqueVersionChangeGatesRecycledIdentityBeforeFullRead() = blockingReplacement {
        store.fence = store.fence.withFence("external_primary", "v2", 1)
        store.rows = listOf(row("external_primary", MediaKind.IMAGE, 1).copy(displayName = "recycled"))
    }

    @Test
    fun generationRegressionGatesCachedIdentityBeforeFullRead() = blockingReplacement {
        store.fence = store.fence.withFence("external_primary", "v1", 0)
        store.rows = emptyList()
    }

    @Test
    fun unknownCheckpointRequiresBlockingReplacement() = blockingReplacement {
        fixture.database.openHelper.writableDatabase.execSQL(
            "UPDATE volume_checkpoint SET opaqueVersion = '' WHERE volumeName = 'external_primary'",
        )
    }

    @Test
    fun missingCheckpointRequiresBlockingReplacement() = blockingReplacement {
        fixture.database.openHelper.writableDatabase.execSQL(
            "DELETE FROM volume_checkpoint WHERE volumeName = 'external_primary'",
        )
    }

    @Test
    fun newVolumeRequiresBlockingReplacement() = blockingReplacement {
        fixture.volumes.names = fixture.volumes.names + "new_card"
        store.fence = store.fence.withFence("new_card", "new", 1)
        store.rows = store.rows + row("new_card", MediaKind.VIDEO, 2)
    }

    @Test
    fun remountedVolumeRequiresBlockingReplacementEvenWithSameFence() = blockingReplacement {
        dao.gateMountedVolumes(setOf("card"))
    }

    @Test
    fun albumMetadataBackfillRequiresBlockingFullRead() = blockingReplacement {
        fixture.database.openHelper.writableDatabase.execSQL(
            "UPDATE access_state SET albumMetadataReady = 0",
        )
        store.rows = store.rows.map { it.copy(relativePath = "Pictures/Backfilled/") }
    }

    @Test
    fun permissionShrinkRequiresBlockingReplacement() = blockingReplacement {
        fixture.permission.scope = MediaAccessScope(MediaGrant.DENIED, MediaGrant.FULL)
    }

    @Test
    fun selectedReselectionWithSameClassificationGatesRevokedRows() = blockingReplacement(
        initialScope = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED),
    ) {
        store.rows = emptyList()
    }

    @Test
    fun permissionExpansionRequiresBlockingReplacement() = blockingReplacement(
        initialScope = MediaAccessScope(MediaGrant.FULL, MediaGrant.DENIED),
    ) {
        fixture.permission.scope = FULL
        store.rows = store.rows + row("external_primary", MediaKind.VIDEO, 2)
    }

    @Test
    fun failedInitialFenceNeverExposesCachedIdentity() = runTest {
        seed()
        store.fenceFailure = MediaStoreFailure.ProviderUnavailable("external_primary")
        coordinator.refreshForTest(RefreshTrigger.RESUME)
        assertTrue(coordinator.state.value is LibraryState.Unavailable)
        assertEquals(0, dao.timelineCount())
        assertEquals(2, store.snapshotCalls)
    }

    @Test
    fun versionChangeAfterDeltaReadIsRejectedAndGatedBeforeReplacement() = runTest {
        seed()
        store.rows = store.rows + row("external_primary", MediaKind.IMAGE, 2)
            .copy(generationModified = 2)
        store.fence = store.fence.withFence("external_primary", "v1", 2)
        store.afterCanonical = { volume ->
            if (volume == "external_primary") {
                store.fence = store.fence.withFence(volume, "v2", 1)
                store.rows = listOf(row(volume, MediaKind.IMAGE, 1).copy(displayName = "recycled"))
            }
        }
        val fullStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        store.beforeSnapshot = { _ ->
            fullStarted.complete(Unit)
            release.await()
        }
        val refresh = launch { coordinator.refreshForTest(RefreshTrigger.RESUME) }
        fullStarted.await()
        assertEquals(LibraryState.Bootstrapping, coordinator.state.value)
        assertEquals(0, dao.timelineCount())
        assertEquals(1L, dao.checkpoint("external_primary")?.durableGeneration)
        assertEquals(listOf(1L), dao.mediaRowsForTest().map { it.mediaStoreId })
        release.complete(Unit)
        refresh.join()
        assertEquals("v2", dao.checkpoint("external_primary")?.opaqueVersion)
        assertEquals("recycled", dao.mediaRowsForTest().single().displayName)
    }

    @Test
    fun generationAdvanceAfterDeltaReadRetriesWithoutCommittingStaleCandidate() = runTest {
        seed()
        store.rows = store.rows + row("external_primary", MediaKind.IMAGE, 2)
            .copy(generationModified = 2)
        store.fence = store.fence.withFence("external_primary", "v1", 2)
        var primaryRuns = 0
        val retryStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        store.beforeCanonical = { volume, _ ->
            if (volume == "external_primary" && ++primaryRuns == 2) {
                retryStarted.complete(Unit)
                release.await()
            }
        }
        store.afterCanonical = { volume ->
            if (volume == "external_primary" && primaryRuns == 1) {
                store.fence = store.fence.withFence(volume, "v1", 3)
                store.rows = store.rows + row(volume, MediaKind.VIDEO, 3).copy(generationModified = 3)
            }
        }
        val refresh = launch { coordinator.refreshForTest(RefreshTrigger.RESUME) }
        retryStarted.await()
        assertEquals(1L, dao.checkpoint("external_primary")?.durableGeneration)
        assertEquals(listOf(1L), dao.mediaRowsForTest().map { it.mediaStoreId })
        assertTrue((coordinator.state.value as LibraryState.Ready).refreshing)
        release.complete(Unit)
        refresh.join()
        assertEquals(3L, dao.checkpoint("external_primary")?.durableGeneration)
        assertEquals(listOf(3L, 2L, 1L), dao.mediaRowsForTest().map { it.mediaStoreId })
        assertEquals(1, store.snapshotCalls)
    }

    @Test
    fun repeatedStaleFencesTerminateWithFailureAndNoCheckpointAdvance() = runTest {
        seed()
        store.afterCanonical = { volume ->
            val fence = store.fence.volumes.getValue(volume)
            store.fence = store.fence.withFence(volume, fence.opaqueVersion, fence.generation + 1)
        }
        coordinator.refreshForTest(RefreshTrigger.RESUME)
        val failed = coordinator.state.value as LibraryState.Ready
        assertTrue(failed.refreshFailed)
        assertFalse(failed.refreshing)
        assertEquals(1L, failed.presentationRevision)
        assertEquals(1L, dao.checkpoint("external_primary")?.durableGeneration)
        assertEquals(4, store.canonicalCalls)
        assertEquals(1, store.snapshotCalls)
    }

    @Test
    fun permissionLossDuringDeltaReadGatesRowsWithoutCommittingCandidate() = runTest {
        seed()
        store.afterCanonical = { fixture.permission.scope = DENIED }
        coordinator.refreshForTest(RefreshTrigger.RESUME)
        assertTrue(coordinator.state.value is LibraryState.Denied)
        assertEquals(0, dao.timelineCount())
    }

    @Test
    fun ejectDuringDeltaReadGatesAbsentVolumeAndKeepsOtherVolumeUsable() = runTest {
        store.rows = listOf(
            row("external_primary", MediaKind.IMAGE, 1),
            row("card", MediaKind.VIDEO, 2),
        )
        coordinator.refreshForTest()
        store.afterCanonical = { volume ->
            if (volume == "card") fixture.volumes.names = setOf("external_primary")
        }
        coordinator.refreshForTest(RefreshTrigger.RESUME)
        val ready = coordinator.state.value as LibraryState.Ready
        assertEquals(1, ready.itemCount)
        assertFalse(ready.refreshing)
        assertEquals(false, dao.checkpoint("card")?.mounted)
        assertEquals(1L, dao.checkpoint("card")?.durableGeneration)
        assertEquals(1, store.snapshotCalls)
    }

    @Test
    fun cancellationAfterAccessLossDoesNotLeaveRevokedRowsVisible() = runTest {
        seed()
        val started = CompletableDeferred<Unit>()
        store.beforeCanonical = { _, _ ->
            started.complete(Unit)
            CompletableDeferred<Unit>().await()
        }
        val refresh = launch { coordinator.refreshForTest(RefreshTrigger.RESUME) }
        started.await()
        fixture.permission.scope = DENIED
        refresh.cancelAndJoin()
        assertFalse(coordinator.state.value is LibraryState.Ready)
        assertEquals(0, dao.timelineCount())
        assertEquals(1L, dao.checkpoint("external_primary")?.durableGeneration)
    }

    private fun blockingReplacement(
        initialScope: MediaAccessScope = FULL,
        change: suspend () -> Unit,
    ) = runTest {
        fixture.permission.scope = initialScope
        seed()
        change()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        store.beforeSnapshot = { _ ->
            started.complete(Unit)
            release.await()
        }
        val refresh = launch { coordinator.refreshForTest(RefreshTrigger.RESUME) }
        started.await()
        assertEquals(LibraryState.Bootstrapping, coordinator.state.value)
        assertEquals(0, dao.timelineCount())
        assertEquals(false, dao.accessState()?.albumMetadataReady)
        assertEquals(0, store.canonicalCalls)
        release.complete(Unit)
        refresh.join()
        val ready = coordinator.state.value as LibraryState.Ready
        assertFalse(ready.refreshing)
        assertFalse(ready.refreshFailed)
        assertEquals(true, dao.accessState()?.albumMetadataReady)
        val expected = store.rows.filter { fixture.permission.scope.allows(it.kind) }
        assertEquals(expected.map { it.toMediaItem(dao.accessState()!!.accessEpoch) }.toSet(), dao.mediaRowsForTest().toSet())
        assertEquals(2, store.snapshotCalls)
    }

    private suspend fun seed() {
        store.rows = listOf(row("external_primary", MediaKind.IMAGE, 1))
        coordinator.refreshForTest()
    }
}
