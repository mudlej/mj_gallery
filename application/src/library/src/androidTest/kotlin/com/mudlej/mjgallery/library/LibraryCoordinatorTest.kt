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
    private lateinit var database: LibraryDatabase
    private lateinit var permission: FakePermission
    private lateinit var volumes: FakeVolumes
    private lateinit var invalidations: FakeInvalidations
    private lateinit var mediaStore: FakeMediaStore
    private lateinit var coordinator: LibraryCoordinator

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            LibraryDatabase::class.java,
        ).build()
        permission = FakePermission(FULL)
        volumes = FakeVolumes(setOf("external_primary", "card"))
        invalidations = FakeInvalidations()
        mediaStore = FakeMediaStore()
        coordinator = LibraryCoordinator(
            permission,
            volumes,
            mediaStore,
            invalidations,
            database.libraryDao(),
        )
    }

    @After fun close() = database.close()

    @Test
    fun bothDeniedMakesNoProviderQuery() = runTest {
        permission.scope = DENIED
        coordinator.refreshForTest()
        assertEquals(0, mediaStore.snapshotCalls)
        assertTrue(coordinator.state.value is LibraryState.Denied)
        assertEquals(0, database.libraryDao().timelineCount())
    }

    @Test
    fun selectedAndMixedSnapshotsUseEveryVolumeAndOnlyGrantedKinds() = runTest {
        permission.scope = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.DENIED)
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 2))
        coordinator.refreshForTest()
        assertEquals(setOf("external_primary", "card"), mediaStore.lastVolumes)
        assertEquals(permission.scope, mediaStore.lastScope)
        assertEquals(1, database.libraryDao().timelineCount())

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
        coordinator.state.first { it is LibraryState.Ready && it.timelineIndex.itemCount == 1 }

        assertEquals(2, mediaStore.snapshotCalls)
        assertEquals(listOf(2L), database.libraryDao().mediaRowsForTest().map { it.mediaStoreId })
        assertEquals(1, (coordinator.state.value as LibraryState.Ready).timelineIndex.itemCount)
    }

    @Test
    fun providerFailureNeverPublishesAndRetryCanPublishEmpty() = runTest {
        mediaStore.failure = MediaStoreFailure.QueryUnavailable("external_primary", MediaKind.IMAGE)
        coordinator.refreshForTest()
        assertTrue(coordinator.state.value is LibraryState.Unavailable)
        assertEquals(0, database.libraryDao().timelineCount())

        mediaStore.failure = null
        mediaStore.rows = emptyList()
        coordinator.refreshForTest(RefreshTrigger.RETRY)
        val ready = coordinator.state.value as LibraryState.Ready
        assertEquals(0, ready.timelineIndex.itemCount)
    }

    @Test
    fun unchangedFullAccessPublishesCachedProjectionBeforeProviderCompletes() = runTest {
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 7))
        coordinator.refreshForTest()

        val providerStarted = CompletableDeferred<Unit>()
        val releaseProvider = CompletableDeferred<Unit>()
        val blockedProvider = FakeMediaStore().apply {
            rows = listOf(row("external_primary", MediaKind.IMAGE, 7))
            beforeSnapshot = {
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
        )

        recreated.start(this)
        providerStarted.await()
        val cachedReady = recreated.state.value as LibraryState.Ready
        assertEquals(FULL, cachedReady.scope)
        assertEquals(1, cachedReady.timelineIndex.itemCount)
        assertEquals(1, database.libraryDao().timelineCount())
        releaseProvider.complete(Unit)
        recreated.state.first { it is LibraryState.Ready && !it.refreshFailed }
    }

    @Test
    fun unchangedScopeFailureKeepsNonEmptyProjectionVisibleWithRetryState() = runTest {
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 7))
        coordinator.refreshForTest()
        mediaStore.failure = MediaStoreFailure.QueryUnavailable("external_primary", MediaKind.IMAGE)

        coordinator.refreshForTest(RefreshTrigger.RESUME)

        val failedReady = coordinator.state.value as LibraryState.Ready
        assertEquals(FULL, failedReady.scope)
        assertEquals(1, failedReady.timelineIndex.itemCount)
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
        mediaStore.beforeSnapshot = { call ->
            if (call == 2) {
                providerStarted.complete(Unit)
                releaseProvider.await()
            }
        }

        val refresh = launch { coordinator.refreshForTest(RefreshTrigger.RESUME) }
        providerStarted.await()
        val ejectedReady = coordinator.state.value as LibraryState.Ready
        assertEquals(FULL, ejectedReady.scope)
        assertEquals(1, ejectedReady.timelineIndex.itemCount)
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
    }

    @Test
    fun exactInsertPublishesBeforeBlockedCanonicalSweepCompletes() = runTest {
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 1))
        coordinator.start(this)
        coordinator.state.first { it is LibraryState.Ready && it.timelineIndex.itemCount == 1 }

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
        releaseCanonical.complete(Unit)
        awaitCondition {
            database.libraryDao().checkpoint("external_primary")?.durableGeneration == 2L
        }
    }

    @Test
    fun exactDisappearanceRemovesKeyAndCanonicalSweepClosesDeletion() = runTest {
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 1))
        coordinator.start(this)
        coordinator.state.first { it is LibraryState.Ready && it.timelineIndex.itemCount == 1 }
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
    fun versionChangeUsesFullVolumeReplacementBeforePublishingNewRows() = runTest {
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 1))
        coordinator.start(this)
        coordinator.state.first { it is LibraryState.Ready }
        mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 2))
        mediaStore.fence = mediaStore.fence.withFence("external_primary", "v2", 1)

        invalidations.emit(LibraryInvalidation.Collection("external_primary", MediaKind.IMAGE))
        awaitCondition { mediaStore.snapshotCalls == 2 }

        assertEquals(2, mediaStore.snapshotCalls)
        assertEquals(
            listOf(2L),
            database.libraryDao().mediaRowsForTest()
                .filter { it.volumeName == "external_primary" }
                .map { it.mediaStoreId },
        )
        assertEquals("v2", database.libraryDao().checkpoint("external_primary")?.opaqueVersion)
    }

    @Test
    fun volumeChangeImmediatelyGatesEjectedRowsAndUpdatesRegistrations() = runTest {
        mediaStore.rows = listOf(
            row("external_primary", MediaKind.IMAGE, 1),
            row("card", MediaKind.IMAGE, 2),
        )
        coordinator.start(this)
        coordinator.state.first { it is LibraryState.Ready && it.timelineIndex.itemCount == 2 }
        volumes.names = setOf("external_primary")

        invalidations.emit(LibraryInvalidation.VolumesChanged)
        awaitCondition {
            invalidations.registrations == FULL to setOf("external_primary")
        }

        assertEquals(FULL to setOf("external_primary"), invalidations.registrations)
        assertEquals(1, database.libraryDao().timelineCount())
        assertEquals(false, database.libraryDao().checkpoint("card")?.mounted)
        val fullCallsBeforeRemount = mediaStore.snapshotCalls
        volumes.names = setOf("external_primary", "card")
        invalidations.emit(LibraryInvalidation.VolumesChanged)
        awaitCondition {
            database.libraryDao().checkpoint("card")?.mounted == true &&
                invalidations.registrations == FULL to setOf("external_primary", "card")
        }
        assertEquals(fullCallsBeforeRemount, mediaStore.snapshotCalls)
    }


    @Test
    fun volumeFailuresAreIsolatedAndCancellationNeverAdvancesCheckpoint() = runTest {
        mediaStore.rows = listOf(
            row("external_primary", MediaKind.IMAGE, 1),
            row("card", MediaKind.IMAGE, 2),
        )
        coordinator.start(this)
        coordinator.state.first { it is LibraryState.Ready && it.timelineIndex.itemCount == 2 }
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

    private suspend fun awaitCondition(condition: suspend () -> Boolean) {
        withContext(Dispatchers.IO) {
            withTimeout(3_000) {
                while (!condition()) delay(10)
            }
        }
    }

    private class FakePermission(var scope: MediaAccessScope) : MediaPermissionGateway {
        override fun currentScope() = scope
    }

    private class FakeVolumes(var names: Set<String>) : MountedVolumeGateway {
        override suspend fun currentSpecificVolumes() = names
    }

    private class FakeMediaStore : MediaStoreGateway {
        var rows: List<StagedMedia> = emptyList()
        var failure: MediaStoreFailure? = null
        var snapshotCalls = 0
        var lastVolumes: Set<String> = emptySet()
        var lastScope: MediaAccessScope? = null
        var onSnapshot: () -> Unit = {}
        var failureOnSecondSnapshot = false
        var cancelAfterStage = false
        var beforeSnapshot: suspend (call: Int) -> Unit = {}
        var fence = SnapshotFence(
            mapOf(
                "external_primary" to VolumeFence("v1", 1),
                "card" to VolumeFence("v1", 1),
            ),
        )

        @Volatile var exactCalls = 0
        @Volatile var canonicalCalls = 0
        var beforeCanonical: suspend (volumeName: String, call: Int) -> Unit = { _, _ -> }
        val canonicalFailureVolumes = mutableSetOf<String>()
        val cancelCanonicalVolumes = mutableSetOf<String>()
        override suspend fun stageFullReplacement(
            volumeNames: Set<String>,
            scope: MediaAccessScope,
            runSink: SnapshotRunSink,
        ): Either<MediaStoreFailure, SnapshotFence> {
            snapshotCalls++
            lastVolumes = volumeNames
            lastScope = scope
            failure?.let { return it.left() }
            val snapshotRows = rows
            beforeSnapshot(snapshotCalls)
            runSink.stage(snapshotRows)
            if (cancelAfterStage) throw CancellationException("controlled")
            snapshotRows.groupBy { it.volumeName to it.kind }.forEach { (identity, values) ->
                runSink.markAccessible(identity.first, identity.second, values.map { it.mediaStoreId })
                runSink.discardInaccessible(identity.first, identity.second)
            }
            onSnapshot()
            if (failureOnSecondSnapshot && snapshotCalls > 1) {
                return MediaStoreFailure.QueryUnavailable("external_primary", null).left()
            }
            return SnapshotFence(fence.volumes.filterKeys { it in volumeNames }).right()
        }
        override suspend fun queryExact(
            key: MediaKey,
        ): Either<MediaStoreFailure, StagedMedia?> {
            exactCalls += 1
            return rows.firstOrNull {
                it.volumeName == key.volumeName &&
                    it.kind == key.kind &&
                    it.mediaStoreId == key.mediaStoreId
            }.right()
        }

        override suspend fun stageCanonicalDelta(
            volumeName: String,
            scope: MediaAccessScope,
            opaqueVersion: String,
            durableGeneration: Long,
            runSink: SnapshotRunSink,
        ): Either<MediaStoreFailure, VolumeFence> {
            failure?.let { return it.left() }
            canonicalCalls += 1
            beforeCanonical(volumeName, canonicalCalls)
            if (volumeName in cancelCanonicalVolumes) {
                throw CancellationException("controlled canonical")
            }
            if (volumeName in canonicalFailureVolumes) {
                return MediaStoreFailure.QueryUnavailable(volumeName, null).left()
            }
            val currentFence = requireNotNull(fence.volumes[volumeName])
            if (
                currentFence.opaqueVersion != opaqueVersion ||
                currentFence.generation < durableGeneration
            ) {
                return MediaStoreFailure.StaleSnapshot(volumeName).left()
            }
            val volumeRows = rows.filter { it.volumeName == volumeName }
            runSink.stage(volumeRows.filter { it.generationModified > durableGeneration })
            MediaKind.entries.filter { kind ->
                when (kind) {
                    MediaKind.IMAGE -> !scope.imagesDenied
                    MediaKind.VIDEO -> !scope.videosDenied
                }
            }.forEach { kind ->
                runSink.markAccessible(
                    volumeName,
                    kind,
                    volumeRows.filter {
                        it.kind == kind && !it.isPending && !it.isTrashed
                    }.map(StagedMedia::mediaStoreId),
                )
                runSink.discardInaccessible(volumeName, kind)
            }
            return currentFence.right()
        }

        override suspend fun currentFence(
            volumeNames: Set<String>,
        ): Either<MediaStoreFailure, SnapshotFence> =
            SnapshotFence(fence.volumes.filterKeys { it in volumeNames }).right()
    }

    private class FakeInvalidations : LibraryInvalidationSource {
        private var listener: ((LibraryInvalidation) -> Unit)? = null
        var registrations: Pair<MediaAccessScope, Set<String>>? = null

        override fun start(listener: (LibraryInvalidation) -> Unit) {
            check(this.listener == null)
            this.listener = listener
        }

        override fun updateRegistrations(scope: MediaAccessScope, volumes: Set<String>) {
            registrations = scope to volumes
        }

        fun emit(invalidation: LibraryInvalidation) {
            requireNotNull(listener).invoke(invalidation)
        }
    }

    private companion object {
        val FULL = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val DENIED = MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED)

        fun key(volume: String, kind: MediaKind, id: Long): MediaKey =
            requireNotNull(MediaKey.create(volume, kind, id).getOrNull())

        fun SnapshotFence.withFence(
            volumeName: String,
            opaqueVersion: String,
            generation: Long,
        ): SnapshotFence = copy(
            volumes = volumes + (volumeName to VolumeFence(opaqueVersion, generation)),
        )

        fun row(volume: String, kind: MediaKind, id: Long) = StagedMedia(
            volumeName = volume,
            kind = kind,
            mediaStoreId = id,
            displayName = "$id",
            mimeType = if (kind == MediaKind.IMAGE) "image/jpeg" else "video/mp4",
            width = 10,
            height = 10,
            durationMillis = 0,
            timelineInstant = id,
            dateAdded = id,
            generationModified = 1,
            size = 1,
        )
    }
}
