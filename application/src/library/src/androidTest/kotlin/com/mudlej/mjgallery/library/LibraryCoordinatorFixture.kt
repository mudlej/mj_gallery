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
import com.mudlej.mjgallery.library.db.COLLECTION_PROJECTION_CALLBACK
import com.mudlej.mjgallery.library.db.LIBRARY_MIGRATIONS
import com.mudlej.mjgallery.library.db.LibraryDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals

internal class LibraryCoordinatorFixture(databaseName: String? = null, migrate: Boolean = false) {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    val database = if (databaseName == null) {
        Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java)
            .addCallback(COLLECTION_PROJECTION_CALLBACK).build()
    } else {
        Room.databaseBuilder(context, LibraryDatabase::class.java, databaseName)
            .addCallback(COLLECTION_PROJECTION_CALLBACK)
            .apply { if (migrate) addMigrations(*LIBRARY_MIGRATIONS) }.build()
    }
    val permission = FakePermission(FULL)
    val volumes = FakeVolumes(setOf("external_primary", "card"))
    val invalidations = FakeInvalidations()
    val mediaStore = FakeMediaStore()
    val gates = VolumeGateRegistry()
    val coordinator = LibraryCoordinator(
        permission,
        volumes,
        mediaStore,
        invalidations,
        database.libraryDao(),
        gates,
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
    var afterCanonical: suspend (volumeName: String) -> Unit = {}
    var beforeFence: suspend (volumes: Set<String>) -> Unit = {}
    var beforeExact: suspend () -> Unit = {}
    var afterExact: suspend () -> Unit = {}
    var fenceFailure: MediaStoreFailure? = null
    var canonicalRowsRead = 0
    var idSweepCalls = 0
    val sweepAfterGenerations = mutableListOf<Long?>()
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
        val snapshotRows = rows.filter { it.volumeName in volumeNames && scope.allows(it.kind) }
        beforeSnapshot(snapshotCalls)
        snapshotRows.chunked(STAGE_BATCH).forEach { runSink.stage(it) }
        if (cancelAfterStage) throw CancellationException("controlled")
        snapshotRows.groupBy { it.volumeName to it.kind }.forEach { (identity, values) ->
            values.filterNot { it.isPending }.map { it.mediaStoreId }.chunked(STAGE_BATCH).forEach {
                runSink.markAccessible(identity.first, identity.second, it)
            }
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
        beforeExact()
        val row = rows.firstOrNull {
            it.volumeName == key.volumeName && it.kind == key.kind &&
                it.mediaStoreId == key.mediaStoreId
        }
        afterExact()
        return row.right()
    }

    override suspend fun stageCanonicalDelta(
        volumeName: String,
        scope: MediaAccessScope,
        opaqueVersion: String,
        durableGeneration: Long,
        runSink: SnapshotRunSink,
    ): Either<MediaStoreFailure, VolumeFence> {
        canonicalCalls += 1
        beforeCanonical(volumeName, canonicalCalls)
        failure?.let { return it.left() }
        if (volumeName in cancelCanonicalVolumes) throw CancellationException("controlled canonical")
        if (volumeName in canonicalFailureVolumes) {
            return MediaStoreFailure.QueryUnavailable(volumeName, null).left()
        }
        val currentFence = requireNotNull(fence.volumes[volumeName])
        if (currentFence.opaqueVersion != opaqueVersion || currentFence.generation < durableGeneration) {
            return MediaStoreFailure.StaleSnapshot(volumeName).left()
        }
        val volumeRows = rows.filter { it.volumeName == volumeName && scope.allows(it.kind) }
        val delta = volumeRows.filter {
            it.generationModified > durableGeneration && it.generationModified <= currentFence.generation
        }
        canonicalRowsRead += delta.size
        runSink.stage(delta)
        MediaKind.entries.filter { kind ->
            when (kind) {
                MediaKind.IMAGE -> !scope.imagesDenied
                MediaKind.VIDEO -> !scope.videosDenied
            }
        }.forEach { kind ->
            idSweepCalls++
            sweepAfterGenerations += runSink.idSweepAfterGeneration
            runSink.markAccessible(
                volumeName,
                kind,
                volumeRows.filter { it.kind == kind && !it.isPending && it.generationModified > (runSink.idSweepAfterGeneration ?: -1L) }
                    .map(StagedMedia::mediaStoreId),
            )
            runSink.discardInaccessible(volumeName, kind)
        }
        afterCanonical(volumeName)
        return currentFence.right()
    }

    override suspend fun currentFence(
        volumeNames: Set<String>,
    ): Either<MediaStoreFailure, SnapshotFence> {
        beforeFence(volumeNames)
        fenceFailure?.let { return it.left() }
        return SnapshotFence(fence.volumes.filterKeys { it in volumeNames }).right()
    }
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

private const val STAGE_BATCH = 400
