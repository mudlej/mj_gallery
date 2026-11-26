package com.mudlej.mjgallery.library

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryAuthorityFenceTest {
    private lateinit var fixture: LibraryCoordinatorFixture
    private val dao get() = fixture.database.libraryDao()
    private val store get() = fixture.mediaStore
    private val coordinator get() = fixture.coordinator
    private val primary = "external_primary"

    @Before fun setUp() { fixture = LibraryCoordinatorFixture() }
    @After fun tearDown() = fixture.close()

    @Test fun changeBeforeExactReadRejectsCandidate() = exactRace("before")
    @Test fun changeAfterExactReadRejectsCandidate() = exactRace("after")
    @Test fun changeWhileWaitingForSharedGateRejectsCandidate() = exactRace("gate")
    @Test fun staleNullExactReadCannotRemoveExistingItem() = exactRace("after", missing = true)

    private fun exactRace(boundary: String, missing: Boolean = false) = runTest {
        fixture.volumes.names = setOf(primary)
        store.rows = listOf(row(primary, MediaKind.IMAGE, 1))
        coordinator.start(backgroundScope)
        awaitCondition { coordinator.state.value is LibraryState.Ready }
        backgroundScope.coroutineContext.job.children.toList().joinAll()
        val original = dao.mediaRowsForTest()
        val checkpoint = dao.checkpoint(primary)
        store.rows = if (missing) emptyList() else store.rows.map { it.copy(displayName = "candidate") }
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val canonicalStarted = CompletableDeferred<Unit>()
        val canonicalRelease = CompletableDeferred<Unit>()
        store.beforeCanonical = { _, _ ->
            canonicalStarted.complete(Unit)
            canonicalRelease.await()
        }
        if (boundary == "before") store.beforeExact = { reached.complete(Unit); release.await() }
        if (boundary == "after") store.afterExact = { reached.complete(Unit); release.await() }
        val held = CompletableDeferred<Unit>()
        val holder = if (boundary == "gate") launch {
            fixture.gates.withVolume(primary) { held.complete(Unit); release.await() }
        } else null
        if (holder != null) {
            held.await()
            var fences = 0
            store.beforeFence = { if (++fences == 2) reached.complete(Unit) }
        }
        try {
            fixture.invalidations.emit(LibraryInvalidation.Exact(key(primary, MediaKind.IMAGE, 1)))
            reached.await()
            store.rows = if (missing) listOf(row(primary, MediaKind.IMAGE, 1)) else store.rows.map { it.copy(displayName = "fresh") }
            store.fence = store.fence.withFence(primary, "v1", 2)
            release.complete(Unit)
            canonicalStarted.await()
            assertEquals(2, store.exactCalls)
            if (missing) assertEquals(original, dao.mediaRowsForTest())
            else assertEquals(original.map { it.copy(displayName = "fresh", nameSortKey = "1fresh", displayNameSearch = "fresh") }, dao.mediaRowsForTest())
            assertEquals(checkpoint, dao.checkpoint(primary))
            assertEquals(1, dao.timelineCount())
        } finally {
            release.complete(Unit)
            canonicalRelease.complete(Unit)
            holder?.join()
            backgroundScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test fun revocationGatesRowsWhileProviderThreadCannotBeCancelled() = blockedPermissionScan(false)
    @Test fun selectedReselectionInvalidatesBlockedScanDespiteSameBooleans() = blockedPermissionScan(true)

    private fun blockedPermissionScan(selected: Boolean) = runTest {
        fixture.volumes.names = setOf(primary)
        if (selected) fixture.permission.scope = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED)
        store.rows = listOf(row(primary, MediaKind.IMAGE, 1))
        coordinator.refreshForTest()
        val checkpoint = dao.checkpoint(primary)
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val exited = CompletableDeferred<Unit>()
        val block: suspend () -> Unit = {
            withContext(Dispatchers.IO) {
                entered.complete(Unit)
                release.await()
                exited.complete(Unit)
            }
        }
        if (selected) store.beforeSnapshot = { block() } else store.beforeCanonical = { _, _ -> block() }
        coordinator.start(backgroundScope)
        entered.await()
        val blockedEpoch = requireNotNull(dao.accessState()).accessEpoch
        if (!selected) fixture.permission.scope = DENIED
        store.rows = emptyList()
        try {
            coordinator.requestRefresh(RefreshTrigger.PERMISSION_RESULT)
            coordinator.requestRefresh(RefreshTrigger.RESUME)
            awaitCondition { requireNotNull(dao.accessState()).accessEpoch > blockedEpoch }
            assertEquals(0, dao.timelineCount())
            assertFalse(coordinator.state.value is LibraryState.Ready)
            assertFalse(exited.isCompleted)
            assertEquals(checkpoint, dao.checkpoint(primary))
            store.beforeSnapshot = {}
            store.beforeCanonical = { _, _ -> }
            release.countDown()
            awaitCondition {
                if (selected) (coordinator.state.value as? LibraryState.Ready)?.itemCount == 0
                else coordinator.state.value is LibraryState.Denied
            }
            assertEquals(0, dao.timelineCount())
        } finally {
            release.countDown()
            backgroundScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test fun exactFastLaneOnAnotherVolumeBypassesBlockedCanonicalScan() = runTest {
        val card = "card"
        store.rows = listOf(
            row(primary, MediaKind.IMAGE, 1),
            row(card, MediaKind.IMAGE, 2),
        )
        coordinator.start(backgroundScope)
        awaitCondition { (coordinator.state.value as? LibraryState.Ready)?.itemCount == 2 }
        backgroundScope.coroutineContext.job.children.toList().joinAll()
        val canonicalStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        store.beforeCanonical = { volume, _ ->
            if (volume == primary) {
                canonicalStarted.complete(Unit)
                release.await()
            }
        }
        store.fence = store.fence.withFence(primary, "v1", 2)
        fixture.invalidations.emit(LibraryInvalidation.Collection(primary, MediaKind.IMAGE))
        canonicalStarted.await()
        store.rows = store.rows + row(card, MediaKind.IMAGE, 3).copy(generationModified = 2)
        store.fence = store.fence.withFence(card, "v1", 2)
        try {
            fixture.invalidations.emit(LibraryInvalidation.Exact(key(card, MediaKind.IMAGE, 3)))
            awaitCondition { dao.timelineCount() == 3 }
            assertFalse(release.isCompleted)
            assertEquals(1, store.exactCalls)
        } finally {
            release.complete(Unit)
            backgroundScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test fun selectedAccessRefreshFailureKeepsTheLibraryAndItsObservers() = runTest {
        fixture.permission.scope = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED)
        store.rows = listOf(row(primary, MediaKind.IMAGE, 1))
        coordinator.start(backgroundScope)
        awaitCondition { (coordinator.state.value as? LibraryState.Ready)?.itemCount == 1 }
        backgroundScope.coroutineContext.job.children.toList().joinAll()
        store.canonicalFailureVolumes += primary
        try {
            coordinator.retry()
            awaitCondition { (coordinator.state.value as? LibraryState.Ready)?.refreshFailed == true }
            assertEquals(1, dao.timelineCount())
            assertTrue(fixture.invalidations.registrations?.second?.isNotEmpty() == true)
        } finally {
            backgroundScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test fun selectedRetryKeepsUsableProjectionVisible() = runTest {
        fixture.permission.scope = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED)
        store.rows = listOf(row(primary, MediaKind.IMAGE, 1))
        coordinator.start(backgroundScope)
        awaitCondition { (coordinator.state.value as? LibraryState.Ready)?.itemCount == 1 }
        backgroundScope.coroutineContext.job.children.toList().joinAll()
        val epoch = requireNotNull(dao.accessState()).accessEpoch
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        store.beforeCanonical = { volume, _ ->
            if (volume == primary) {
                started.complete(Unit)
                release.await()
            }
        }
        try {
            coordinator.retry()
            started.await()
            assertEquals(epoch, requireNotNull(dao.accessState()).accessEpoch)
            assertEquals(1, dao.timelineCount())
            assertTrue(coordinator.state.value is LibraryState.Ready)
        } finally {
            release.complete(Unit)
            backgroundScope.coroutineContext.job.cancelAndJoin()
        }
    }
}
