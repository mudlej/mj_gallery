package com.mudlej.mjgallery.library

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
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
class LibraryWarmRefreshTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var fixture: LibraryCoordinatorFixture
    private val dao get() = fixture.database.libraryDao()
    private val store get() = fixture.mediaStore
    private val coordinator get() = fixture.coordinator

    @Before fun setUp() {
        context.deleteDatabase(DATABASE_NAME)
        fixture = LibraryCoordinatorFixture(DATABASE_NAME)
    }

    @After fun tearDown() {
        fixture.close()
        context.deleteDatabase(DATABASE_NAME)
    }

    @Test
    fun persistedStartupShowsRefreshingBeforeDeltaWithoutRewritingUnchangedProjection() = runTest {
        store.rows = listOf(row("external_primary", MediaKind.IMAGE, 1).copy(relativePath = "Pictures/Cached/"))
        coordinator.refreshForTest()
        val before = coordinator.state.value as LibraryState.Ready
        fixture.close()
        fixture = LibraryCoordinatorFixture(DATABASE_NAME)
        store.rows = listOf(row("external_primary", MediaKind.IMAGE, 1).copy(relativePath = "Pictures/Cached/"))
        trackProjectionWrites()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        store.beforeCanonical = { volume, _ ->
            if (volume == "external_primary") {
                started.complete(Unit)
                release.await()
            }
        }

        coordinator.start(this)
        started.await()
        assertEquals(before.copy(refreshing = true), coordinator.state.value)
        assertEquals(1, dao.timelineCount())
        assertEquals(0, store.snapshotCalls)
        val cached = RoomAlbumReader(fixture.database, fixture.database.albumDao(), kotlinx.coroutines.Dispatchers.IO)
            .openCatalog().getOrNull()
        assertEquals(1L, cached?.initialItems?.single()?.summary?.cover?.key?.mediaStoreId)
        assertFalse(release.isCompleted)
        release.complete(Unit)
        coordinator.state.first { it is LibraryState.Ready && !it.refreshing }

        assertEquals(before, coordinator.state.value)
        assertEquals(0, store.snapshotCalls)
        assertEquals(2, store.canonicalCalls)
        assertEquals(0, store.canonicalRowsRead)
        assertEquals(4, store.idSweepCalls)
        assertEquals(0, sqlCount("projection_writes"))
    }

    @Test
    fun resumeKeepsCachedReadyAndRevisionWhileDeltaIsBlocked() = runTest {
        seed()
        val before = coordinator.state.value as LibraryState.Ready
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        store.beforeCanonical = { _, _ ->
            started.complete(Unit)
            release.await()
        }
        val refresh = launch { coordinator.refreshForTest(RefreshTrigger.RESUME) }
        started.await()
        assertEquals(before.copy(refreshing = true), coordinator.state.value)
        assertEquals(1, dao.timelineCount())
        release.complete(Unit)
        refresh.join()
        assertEquals(before, coordinator.state.value)
        assertEquals(1, store.snapshotCalls)
        assertEquals(0, store.canonicalRowsRead)
    }

    @Test
    fun deltaAndIdentitySweepConvergeChangedNewAndDeletedItemsAcrossVolumes() = runTest {
        store.rows = listOf(
            row("external_primary", MediaKind.IMAGE, 1),
            row("external_primary", MediaKind.IMAGE, 2),
            row("card", MediaKind.VIDEO, 3),
        )
        coordinator.refreshForTest()
        store.rows = listOf(
            row("external_primary", MediaKind.IMAGE, 1).copy(
                generationModified = 2, relativePath = "Pictures/Moved/", displayName = "Changé.JPG",
            ),
            row("external_primary", MediaKind.VIDEO, 4).copy(generationModified = 2),
        )
        store.fence = store.fence.withFence("external_primary", "v1", 2)

        coordinator.refreshForTest(RefreshTrigger.RESUME)

        val rows = dao.mediaRowsForTest()
        assertEquals(listOf(4L, 1L), rows.map { it.mediaStoreId })
        assertEquals("Pictures/Moved/", rows.last().relativePath)
        assertEquals("Changé.JPG", rows.last().displayName)
        assertEquals("change.jpg", rows.last().displayNameSearch)
        assertEquals(2L, dao.checkpoint("external_primary")?.durableGeneration)
        assertEquals(1L, dao.checkpoint("card")?.durableGeneration)
        assertEquals(2, store.canonicalRowsRead)
        assertEquals(4, store.idSweepCalls)
        assertEquals(1, store.snapshotCalls)
        val ready = coordinator.state.value as LibraryState.Ready
        assertEquals(2, ready.itemCount)
        assertFalse(ready.refreshFailed)
        assertFalse(ready.refreshing)
        coordinator.refreshForTest(RefreshTrigger.RESUME)
        assertEquals(ready, coordinator.state.value)
    }

    @Test
    fun unchangedGenerationStillSweepsPermanentDeletions() = runTest {
        store.rows = listOf(
            row("external_primary", MediaKind.IMAGE, 1),
            row("external_primary", MediaKind.IMAGE, 2),
        )
        coordinator.refreshForTest()
        store.rows = store.rows.take(1)

        coordinator.refreshForTest(RefreshTrigger.RESUME)

        assertEquals(listOf(1L), dao.mediaRowsForTest().map { it.mediaStoreId })
        assertEquals(1L, dao.checkpoint("external_primary")?.durableGeneration)
        assertEquals(0, store.canonicalRowsRead)
        assertEquals(4, store.idSweepCalls)
        assertEquals(1, store.snapshotCalls)
        assertEquals(2L, (coordinator.state.value as LibraryState.Ready).presentationRevision)
    }

    @Test
    fun failedVolumeIsNotReportedSuccessfulAfterAnotherVolumeCommits() = runTest {
        seed()
        store.rows = store.rows + row("external_primary", MediaKind.IMAGE, 2)
            .copy(generationModified = 2)
        store.fence = store.fence.withFence("external_primary", "v1", 2)
            .withFence("card", "v1", 2)
        store.canonicalFailureVolumes += "card"
        val cardStarted = CompletableDeferred<Unit>()
        store.beforeCanonical = { volume, _ ->
            if (volume == "card") cardStarted.complete(Unit) else cardStarted.await()
        }

        coordinator.refreshForTest(RefreshTrigger.RESUME)

        val failed = coordinator.state.value as LibraryState.Ready
        assertEquals(2, failed.itemCount)
        assertTrue(failed.refreshFailed)
        assertFalse(failed.refreshing)
        assertEquals(1L, dao.checkpoint("card")?.durableGeneration)
        assertEquals(2L, dao.checkpoint("external_primary")?.durableGeneration)
        assertEquals(0, sqlCount("reconcile_staging"))
    }

    @Test
    fun cancellationDiscardsStagingAndClearsRefreshingWithoutSuccessOrRevision() = runTest {
        seed()
        val before = coordinator.state.value as LibraryState.Ready
        store.rows = store.rows + row("external_primary", MediaKind.IMAGE, 2)
            .copy(generationModified = 2)
        store.fence = store.fence.withFence("external_primary", "v1", 2)
        val staged = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        store.afterCanonical = { volume ->
            if (volume == "external_primary") {
                staged.complete(Unit)
                release.await()
            }
        }
        val refresh = launch { coordinator.refreshForTest(RefreshTrigger.RESUME) }
        staged.await()
        assertEquals(before.copy(refreshing = true), coordinator.state.value)
        assertEquals(1, sqlCount("reconcile_staging"))

        refresh.cancelAndJoin()

        assertEquals(before, coordinator.state.value)
        assertEquals(1L, dao.checkpoint("external_primary")?.durableGeneration)
        assertEquals(listOf(1L), dao.mediaRowsForTest().map { it.mediaStoreId })
        assertEquals(0, sqlCount("reconcile_staging"))
    }

    @Test
    fun cancellationDoesNotClearAnEarlierRefreshFailure() = runTest {
        seed()
        store.canonicalFailureVolumes += "card"
        coordinator.refreshForTest(RefreshTrigger.RESUME)
        val failed = coordinator.state.value as LibraryState.Ready
        assertTrue(failed.refreshFailed)
        store.canonicalFailureVolumes.clear()
        val started = CompletableDeferred<Unit>()
        store.beforeCanonical = { _, _ ->
            started.complete(Unit)
            CompletableDeferred<Unit>().await()
        }
        val refresh = launch { coordinator.refreshForTest(RefreshTrigger.RESUME) }
        started.await()
        assertEquals(failed.copy(refreshing = true), coordinator.state.value)
        refresh.cancelAndJoin()
        assertEquals(failed, coordinator.state.value)
    }

    @Test
    fun cancelledBatchRetainsAnAlreadyObservedVolumeFailure() = runTest {
        seed()
        store.canonicalFailureVolumes += "card"
        store.cancelCanonicalVolumes += "external_primary"
        val cardStarted = CompletableDeferred<Unit>()
        store.beforeCanonical = { volume, _ ->
            if (volume == "card") cardStarted.complete(Unit) else cardStarted.await()
        }
        val refresh = launch { coordinator.refreshForTest(RefreshTrigger.RESUME) }
        refresh.join()
        val failed = coordinator.state.value as LibraryState.Ready
        assertTrue(refresh.isCancelled)
        assertTrue(failed.refreshFailed)
        assertFalse(failed.refreshing)
        assertEquals(1L, failed.presentationRevision)
        assertEquals(1L, dao.checkpoint("card")?.durableGeneration)
        assertEquals(1L, dao.checkpoint("external_primary")?.durableGeneration)
    }

    @Test
    fun resumeQueuedDuringStartupStillRevalidatesChangedAccess() = runTest {
        seed()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        store.beforeCanonical = { _, _ ->
            started.complete(Unit)
            release.await()
        }
        coordinator.start(this)
        started.await()
        fixture.permission.scope = DENIED
        coordinator.requestRefresh(RefreshTrigger.RESUME)
        release.complete(Unit)
        coordinator.state.first { it is LibraryState.Denied }
        assertEquals(0, dao.timelineCount())
        assertFalse(coordinator.state.value is LibraryState.Ready)
    }

    @Test
    fun resumeBeforeStartupSweepCoalescesOnlyAfterLiveAccessRevalidation() = runTest {
        seed()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var firstFence = true
        store.beforeFence = {
            if (firstFence) {
                firstFence = false
                started.complete(Unit)
                release.await()
            }
        }
        coordinator.start(backgroundScope)
        started.await()
        coordinator.requestRefresh(RefreshTrigger.RESUME)
        release.complete(Unit)
        coordinator.state.first { it is LibraryState.Ready && !it.refreshing }
        backgroundScope.coroutineContext.job.children.toList().joinAll()
        assertEquals(2, store.canonicalCalls)
        assertEquals(1, store.snapshotCalls)
        assertEquals(4, store.idSweepCalls)
    }

    @Test
    fun coalescedResumeCannotSkipPermissionLossDuringInitialFenceRead() = runTest {
        seed()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        store.beforeFence = {
            started.complete(Unit)
            release.await()
        }
        coordinator.start(backgroundScope)
        started.await()
        fixture.permission.scope = DENIED
        coordinator.requestRefresh(RefreshTrigger.RESUME)
        release.complete(Unit)
        coordinator.state.first { it is LibraryState.Denied }
        backgroundScope.coroutineContext.job.children.toList().joinAll()
        assertEquals(0, store.canonicalCalls)
        assertEquals(0, dao.timelineCount())
    }

    private suspend fun seed() {
        store.rows = listOf(row("external_primary", MediaKind.IMAGE, 1))
        coordinator.refreshForTest()
    }

    @Test
    fun committedVolumePublishesReadableCatalogWhileAnotherVolumeIsStillRefreshing() = runTest {
        store.rows = listOf(row("external_primary", MediaKind.IMAGE, 1).copy(relativePath = "Pictures/Cached/"))
        coordinator.refreshForTest()
        val before = coordinator.state.value as LibraryState.Ready
        store.rows = store.rows + row("external_primary", MediaKind.IMAGE, 2)
            .copy(relativePath = "Pictures/New/", generationModified = 2)
        store.fence = store.fence.withFence("external_primary", "v1", 2)
        val blocked = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        store.beforeCanonical = { volume, _ ->
            if (volume == "card") {
                blocked.complete(Unit)
                release.await()
            }
        }
        val refresh = launch { coordinator.refreshForTest(RefreshTrigger.RESUME) }
        try {
            blocked.await()
            val published = coordinator.state.first {
                it is LibraryState.Ready && it.itemCount == 2
            } as LibraryState.Ready
            assertTrue(published.refreshing)
            assertEquals(before.visibility, published.visibility)
            val catalog = RoomAlbumReader(fixture.database, fixture.database.albumDao(), kotlinx.coroutines.Dispatchers.IO)
                .openCatalog().getOrNull()
            assertEquals(published.presentationRevision, catalog?.presentationRevision)
            assertEquals(2, catalog?.initialItems?.size)
            assertFalse(release.isCompleted)
        } finally {
            release.complete(Unit)
            refresh.join()
        }
    }

    private fun trackProjectionWrites() {
        val db = fixture.database.openHelper.writableDatabase
        db.execSQL("CREATE TABLE projection_writes (tableName TEXT NOT NULL)")
        for (table in listOf("media_item", "volume_checkpoint", "access_state", "timeline_seek_state")) {
            for (operation in listOf("INSERT", "UPDATE", "DELETE")) {
                db.execSQL(
                    "CREATE TRIGGER count_${table}_$operation AFTER $operation ON $table " +
                        "BEGIN INSERT INTO projection_writes VALUES ('$table'); END",
                )
            }
        }
    }

    private fun sqlCount(table: String): Int =
        fixture.database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use {
            check(it.moveToFirst())
            it.getInt(0)
        }

    private companion object {
        const val DATABASE_NAME = "library-warm-refresh-test.db"
    }
}
