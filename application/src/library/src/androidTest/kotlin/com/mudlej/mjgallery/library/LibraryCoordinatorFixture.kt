package com.mudlej.mjgallery.library

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.LibraryDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals

internal class LibraryCoordinatorFixture {
    val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Context>(),
        LibraryDatabase::class.java,
    ).build()
    val permission = FakePermission(FULL)
    val volumes = FakeVolumes(setOf("external_primary", "card"))
    val invalidations = FakeInvalidations()
    val mediaStore = FakeMediaStore()
    val coordinator = LibraryCoordinator(
        permission,
        volumes,
        mediaStore,
        invalidations,
        database.libraryDao(),
    )

    fun close() = database.close()

    suspend fun assertPresentation(
        revision: Long,
        itemCount: Int,
        phase: AccessPhase,
        scope: MediaAccessScope,
    ) {
        val snapshot = requireNotNull(database.timelineDao().presentationSnapshot())
        assertEquals(revision, snapshot.presentationRevision)
        assertEquals(itemCount, snapshot.itemCount)
        assertEquals(itemCount, database.libraryDao().timelineCount())
        assertEquals(phase, snapshot.phase)
        assertEquals(scope, snapshot.scope)
    }
}

internal suspend fun awaitCondition(condition: suspend () -> Boolean) {
    withContext(Dispatchers.IO) {
        withTimeout(3_000) {
            while (!condition()) delay(10)
        }
    }
}

internal class FakePermission(var scope: MediaAccessScope) : MediaPermissionGateway {
    override fun currentScope() = scope
}

internal class FakeVolumes(var names: Set<String>) : MountedVolumeGateway {
    override suspend fun currentSpecificVolumes() = names
}

internal class FakeMediaStore : MediaStoreGateway {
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

    override suspend fun queryExact(key: MediaKey): Either<MediaStoreFailure, StagedMedia?> {
        exactCalls += 1
        return rows.firstOrNull {
            it.volumeName == key.volumeName && it.kind == key.kind &&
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
        if (volumeName in cancelCanonicalVolumes) throw CancellationException("controlled canonical")
        if (volumeName in canonicalFailureVolumes) {
            return MediaStoreFailure.QueryUnavailable(volumeName, null).left()
        }
        val currentFence = requireNotNull(fence.volumes[volumeName])
        if (currentFence.opaqueVersion != opaqueVersion || currentFence.generation < durableGeneration) {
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
                volumeRows.filter { it.kind == kind && !it.isPending && !it.isTrashed }
                    .map(StagedMedia::mediaStoreId),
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

internal class FakeInvalidations : LibraryInvalidationSource {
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

internal val FULL = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
internal val DENIED = MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED)

internal fun key(volume: String, kind: MediaKind, id: Long): MediaKey =
    requireNotNull(MediaKey.create(volume, kind, id).getOrNull())

internal fun SnapshotFence.withFence(
    volumeName: String,
    opaqueVersion: String,
    generation: Long,
): SnapshotFence = copy(volumes = volumes + (volumeName to VolumeFence(opaqueVersion, generation)))

internal fun row(volume: String, kind: MediaKind, id: Long) = StagedMedia(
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
