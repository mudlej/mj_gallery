package com.mudlej.mjgallery.library

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryReplacementGateTest {
    private lateinit var fixture: LibraryCoordinatorFixture
    private val dao get() = fixture.database.libraryDao()
    private val store get() = fixture.mediaStore
    private val primary = "external_primary"
    private val card = "card"

    @Before fun setUp() { fixture = LibraryCoordinatorFixture() }
    @After fun tearDown() = fixture.close()

    @Test fun firstVolumeConflictRejectsFullCandidate() = conflict(primary)
    @Test fun secondVolumeConflictRollsBackHiddenCheckpoints() = conflict(card)

    private fun conflict(volume: String) = runTest {
        seed()
        val originalRows = dao.mediaRowsForTest()
        val original = dao.checkpoints(requireNotNull(dao.accessState()).accessEpoch)
        val epoch = dao.beginScopeReplacement(FULL)
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val staged = CompletableDeferred<Unit>()
        store.onSnapshot = { staged.complete(Unit) }
        val holder = launch {
            fixture.gates.withVolume(volume) { held.complete(Unit); release.await() }
        }
        held.await()
        val replacement = async { reconciliation().replace(FULL, fixture.volumes.names, epoch) }
        try {
            staged.await()
            val independentVolume = if (volume == primary) card else primary
            awaitCondition { dao.checkpoint(independentVolume)?.committedAccessEpoch == epoch }
            assertNull(dao.readPublishedProjection())
            store.fence = store.fence.withFence(volume, "v2", 2)
            release.complete(Unit)
            assertEquals(ReconciliationOutcome.RESET_REQUIRED, replacement.await())
            assertEquals(0, dao.timelineCount())
            assertEquals(original, original.map { requireNotNull(dao.checkpoint(it.volumeName)) })
            assertEquals(originalRows, dao.mediaRowsForTest())
        } finally {
            release.complete(Unit)
            holder.join()
            replacement.cancelAndJoin()
        }
    }

    @Test fun partialCommitStaysHiddenAndCancellationRestoresCheckpoints() = runTest {
        seed()
        val originalRows = dao.mediaRowsForTest()
        val originalEpoch = requireNotNull(dao.accessState()).accessEpoch
        val original = dao.checkpoints(originalEpoch)
        val epoch = dao.beginScopeReplacement(FULL)
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch { fixture.gates.withVolume(card) { held.complete(Unit); release.await() } }
        held.await()
        val replacement = launch { reconciliation().replace(FULL, fixture.volumes.names, epoch) }
        try {
            awaitCondition { dao.checkpoint(primary)?.committedAccessEpoch == epoch }
            assertEquals(0, dao.timelineCount())
            assertNull(dao.readPublishedProjection())
            assertEquals(originalEpoch, dao.checkpoint(card)?.committedAccessEpoch)
            fixture.gates.withVolume(primary) { assertFalse(replacement.isCompleted) }
            replacement.cancelAndJoin()
            assertEquals(original, original.map { requireNotNull(dao.checkpoint(it.volumeName)) })
            assertEquals(originalRows, dao.mediaRowsForTest())
            assertEquals(0, dao.timelineCount())
        } finally {
            release.complete(Unit)
            holder.join()
            replacement.cancelAndJoin()
        }
    }

    @Test fun changeAtFinalPublicationFenceRestoresRowsAndCheckpoints() = runTest {
        seed()
        val originalRows = dao.mediaRowsForTest()
        val original = dao.checkpoints(requireNotNull(dao.accessState()).accessEpoch)
        val epoch = dao.beginScopeReplacement(FULL)
        val finalFence = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var wholeScopeReads = 0
        store.beforeFence = { volumes ->
            if (volumes == fixture.volumes.names && ++wholeScopeReads == 2) {
                finalFence.complete(Unit)
                release.await()
            }
        }
        val replacement = async { reconciliation().replace(FULL, fixture.volumes.names, epoch) }
        try {
            finalFence.await()
            store.fence = store.fence.withFence(card, "v2", 2)
            release.complete(Unit)
            assertEquals(ReconciliationOutcome.RESET_REQUIRED, replacement.await())
            assertEquals(original, original.map { requireNotNull(dao.checkpoint(it.volumeName)) })
            assertEquals(originalRows, dao.mediaRowsForTest())
            assertNull(dao.readPublishedProjection())
        } finally {
            release.complete(Unit)
            replacement.cancelAndJoin()
        }
    }

    @Test fun writesAfterTheCapturedFenceDoNotStarvePublication() = runTest {
        seed()
        val epoch = dao.beginScopeReplacement(FULL)
        val finalFence = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var wholeScopeReads = 0
        store.beforeFence = { volumes ->
            if (volumes == fixture.volumes.names && ++wholeScopeReads == 2) {
                finalFence.complete(Unit)
                release.await()
            }
        }
        val replacement = async { reconciliation().replace(FULL, fixture.volumes.names, epoch) }
        try {
            finalFence.await()
            store.fence = store.fence.withFence(card, "v1", 2)
            release.complete(Unit)
            assertEquals(ReconciliationOutcome.COMPLETE, replacement.await())
            assertNotNull(dao.readPublishedProjection())
        } finally {
            release.complete(Unit)
            replacement.cancelAndJoin()
        }
    }

    @Test fun competingVolumeWorkWaitsAcrossFinalFenceAndPublication() = runTest {
        seed()
        val epoch = dao.beginScopeReplacement(FULL)
        val finalFence = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var wholeScopeReads = 0
        store.beforeFence = { volumes ->
            if (volumes == fixture.volumes.names && ++wholeScopeReads == 2) {
                finalFence.complete(Unit)
                release.await()
            }
        }
        val replacement = async { reconciliation().replace(FULL, fixture.volumes.names, epoch) }
        val attempted = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        var competitor: kotlinx.coroutines.Job? = null
        try {
            finalFence.await()
            competitor = launch {
                attempted.complete(Unit)
                fixture.gates.withVolume(primary) {
                    entered.complete(Unit)
                    assertFalse(dao.readPublishedProjection() == null)
                }
            }
            attempted.await()
            assertFalse(entered.isCompleted)
            release.complete(Unit)
            assertEquals(ReconciliationOutcome.COMPLETE, replacement.await())
            entered.await()
            competitor.join()
        } finally {
            release.complete(Unit)
            competitor?.cancelAndJoin()
            replacement.cancelAndJoin()
        }
    }

    @Test fun accessLossInsideSharedGateCannotPublishReplacement() = runTest {
        seed()
        val epoch = dao.beginScopeReplacement(FULL)
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val staged = CompletableDeferred<Unit>()
        store.onSnapshot = { staged.complete(Unit) }
        val holder = launch { fixture.gates.withVolume(primary) { held.complete(Unit); release.await() } }
        held.await()
        val replacement = async { reconciliation().replace(FULL, fixture.volumes.names, epoch) }
        try {
            staged.await()
            fixture.permission.scope = DENIED
            release.complete(Unit)
            assertEquals(ReconciliationOutcome.RESET_REQUIRED, replacement.await())
            assertEquals(0, dao.timelineCount())
        } finally {
            release.complete(Unit)
            holder.join()
            replacement.cancelAndJoin()
        }
    }

    @Test fun exactChangesAfterCanonicalStagingSurvivePublication() = runTest {
        seed()
        val epoch = dao.accessState()!!.accessEpoch
        store.rows = store.rows.map { if (it.volumeName == primary) it.copy(generationModified = 2) else it }
        store.fence = store.fence.withFence(primary, "v1", 2)
        var interleaved = false
        store.afterCanonical = { volume ->
            if (volume == primary) {
                interleaved = true
                val trashed = store.rows.single { it.volumeName == primary }.copy(isTrashed = true, generationModified = 3)
                val inserted = row(primary, MediaKind.IMAGE, 3).copy(generationModified = 3)
                store.rows = store.rows.filter { it.volumeName != primary } + trashed + inserted
                store.fence = store.fence.withFence(primary, "v1", 3)
                fixture.gates.withVolume(primary) {
                    val fence = dao.checkpoint(primary)!!.copy(durableGeneration = 3)
                    assertTrue(dao.commitExact(epoch, FULL, fence, null, MediaKind.IMAGE, 1, trashed.toTrashItem(epoch, 123)))
                    assertTrue(dao.commitExact(epoch, FULL, fence, inserted.toMediaItem(epoch), MediaKind.IMAGE, 3))
                }
            }
        }

        fixture.coordinator.refreshForTest()

        assertTrue(interleaved)
        assertEquals(setOf(2L, 3L), dao.mediaRowsForTest().map { it.mediaStoreId }.toSet())
        assertEquals(3L, dao.trashItem(primary, MediaKind.IMAGE, 1)?.generationModified)
        assertEquals(2L, dao.checkpoint(primary)?.durableGeneration)
        assertEquals(2, dao.timelineCount())
    }

    private suspend fun seed() {
        store.rows = listOf(row(primary, MediaKind.IMAGE, 1), row(card, MediaKind.VIDEO, 2))
        fixture.coordinator.refreshForTest()
    }

    private fun reconciliation() = ProjectionReconciliation(
        fixture.permission, fixture.volumes, store, dao, fixture.gates,
    )
}
