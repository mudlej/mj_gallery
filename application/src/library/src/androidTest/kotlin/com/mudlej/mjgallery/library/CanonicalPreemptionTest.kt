package com.mudlej.mjgallery.library

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.AccessPhase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CanonicalPreemptionTest {
    private lateinit var fixture: LibraryCoordinatorFixture

    @Before
    fun setUp() {
        fixture = LibraryCoordinatorFixture()
    }

    @After fun close() = fixture.close()

    @Test
    fun exactInvalidationInterruptsARunningCanonicalSweepWhichRunsAgainAfterwards() = runTest {
        val mediaStore = fixture.mediaStore
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 1))
        fixture.coordinator.start(this)
        fixture.coordinator.state.first { it is LibraryState.Ready && it.itemCount == 1 }
        val stuckCall = mediaStore.canonicalCalls + 1
        val sweepStarted = CompletableDeferred<Unit>()
        mediaStore.beforeCanonical = { volumeName, call ->
            if (volumeName == "external_primary" && call == stuckCall) {
                sweepStarted.complete(Unit)
                awaitCancellation()
            }
        }
        fixture.invalidations.emit(LibraryInvalidation.Collection("external_primary", MediaKind.IMAGE))
        sweepStarted.await()

        mediaStore.rows = listOf(
            row("external_primary", MediaKind.IMAGE, 1),
            row("external_primary", MediaKind.IMAGE, 2).copy(generationModified = 2),
        )
        mediaStore.fence = mediaStore.fence.withFence("external_primary", "v1", 2)
        fixture.invalidations.emit(LibraryInvalidation.Exact(key("external_primary", MediaKind.IMAGE, 2)))

        awaitCondition {
            fixture.database.libraryDao().checkpoint("external_primary")?.durableGeneration == 2L
        }
        assertEquals(listOf(2L, 1L), fixture.database.libraryDao().mediaRowsForTest().map { it.mediaStoreId })
        assertEquals(stuckCall + 1, mediaStore.canonicalCalls)
        fixture.assertPresentation(2, 2, AccessPhase.READY, FULL)
    }

    @Test
    fun exactPickupChecksOnlyNewerGenerationsWhileACollectionChangeStillSweepsEveryId() = runTest {
        val mediaStore = fixture.mediaStore
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 1), row("external_primary", MediaKind.IMAGE, 3))
        fixture.coordinator.start(this)
        fixture.coordinator.state.first { it is LibraryState.Ready && it.itemCount == 2 }
        awaitCondition { fixture.database.libraryDao().checkpoint("external_primary") != null }
        val indexed = requireNotNull(fixture.database.libraryDao().checkpoint("external_primary")).durableGeneration

        mediaStore.rows = mediaStore.rows + row("external_primary", MediaKind.IMAGE, 2).copy(generationModified = indexed + 1)
        mediaStore.fence = mediaStore.fence.withFence("external_primary", "v1", indexed + 1)
        fixture.invalidations.emit(LibraryInvalidation.Exact(key("external_primary", MediaKind.IMAGE, 2)))
        awaitCondition {
            fixture.database.libraryDao().checkpoint("external_primary")?.durableGeneration == indexed + 1
        }
        assertEquals(indexed, mediaStore.sweepAfterGenerations.last())
        assertEquals(listOf(3L, 2L, 1L), fixture.database.libraryDao().mediaRowsForTest().map { it.mediaStoreId })

        mediaStore.rows = mediaStore.rows.filterNot { it.mediaStoreId == 3L }
        fixture.invalidations.emit(LibraryInvalidation.Collection("external_primary", MediaKind.IMAGE))
        awaitCondition { fixture.database.libraryDao().mediaRowsForTest().none { it.mediaStoreId == 3L } }
        assertEquals(null, mediaStore.sweepAfterGenerations.last())
        fixture.assertPresentation(fixture.database.timelineDao().presentationSnapshot()!!.presentationRevision, 2, AccessPhase.READY, FULL)
    }
}
