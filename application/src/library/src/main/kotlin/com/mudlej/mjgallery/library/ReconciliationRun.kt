package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.LibraryProjectionDao
import com.mudlej.mjgallery.library.db.MediaItemEntity
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import java.util.UUID

internal abstract class ReconciliationRun(
    private val dao: LibraryProjectionDao,
    private val accessEpoch: Long,
    val id: String = UUID.randomUUID().toString(),
) : SnapshotRunSink {
    override suspend fun stage(rows: List<StagedMedia>) {
        if (rows.isEmpty()) return
        roomWrite {
            dao.insertStaging(rows.map { row -> row.toStaging(id, accessEpoch) })
            rows.groupBy { it.volumeName to it.kind }.forEach { (key, group) ->
                group.map(StagedMedia::mediaStoreId).chunked(CARRY_CHUNK).forEach {
                    dao.carryTrashedDates(id, key.first, key.second, it)
                    dao.carryIndexedDates(id, key.first, key.second, it)
                }
            }
        }
    }

    suspend fun discard() = dao.discardRun(id)

    protected suspend fun markStagedRowsAccessible(
        volumeName: String,
        kind: MediaKind,
        mediaStoreIds: List<Long>,
    ) {
        if (mediaStoreIds.isNotEmpty()) {
            roomWrite { dao.markAccessible(id, volumeName, kind, mediaStoreIds) }
        }
    }

    protected suspend fun discardStagedRowsOutsideFence(volumeName: String, kind: MediaKind) {
        roomWrite { dao.discardInaccessible(id, volumeName, kind) }
    }

    private suspend fun roomWrite(write: suspend () -> Unit) {
        try {
            write()
        } catch (failure: SQLiteException) {
            throw RoomStagingException(failure)
        }
    }
}

internal class FullReplacementRun(
    dao: LibraryProjectionDao,
    accessEpoch: Long,
) : ReconciliationRun(dao, accessEpoch) {

    override suspend fun markAccessible(
        volumeName: String,
        kind: MediaKind,
        mediaStoreIds: List<Long>,
    ) {
        markStagedRowsAccessible(volumeName, kind, mediaStoreIds)
    }

    override suspend fun discardInaccessible(volumeName: String, kind: MediaKind) {
        discardStagedRowsOutsideFence(volumeName, kind)
    }
}

internal class CanonicalDeltaRun(
    dao: LibraryProjectionDao,
    accessEpoch: Long,
    private val volumeName: String,
    override val idSweepAfterGeneration: Long? = null,
) : ReconciliationRun(dao, accessEpoch) {
    private val accessibleIds = LinkedHashMap<MediaKind, MutableSet<Long>>()
    private val stagedIds = LinkedHashMap<MediaKind, MutableSet<Long>>()

    override suspend fun stage(rows: List<StagedMedia>) {
        super.stage(rows)
        rows.forEach { stagedIds.getOrPut(it.kind, ::LinkedHashSet) += it.mediaStoreId }
    }

    override suspend fun markAccessible(
        volumeName: String,
        kind: MediaKind,
        mediaStoreIds: List<Long>,
    ) {
        require(volumeName == this.volumeName)
        accessibleIds.getOrPut(kind, ::LinkedHashSet).addAll(mediaStoreIds)
    }

    override suspend fun discardInaccessible(volumeName: String, kind: MediaKind) {
        require(volumeName == this.volumeName)
        val accessible = accessibleIds.getOrPut(kind, ::LinkedHashSet)
        stagedIds[kind].orEmpty().filter(accessible::contains).chunked(CARRY_CHUNK).forEach {
            markStagedRowsAccessible(volumeName, kind, it)
        }
        discardStagedRowsOutsideFence(volumeName, kind)
    }

    fun activeIds(): Map<MediaKind, Set<Long>> =
        if (idSweepAfterGeneration != null) emptyMap() else accessibleIds
}

internal class RoomStagingException(cause: SQLiteException) : RuntimeException(cause)

internal fun StagedMedia.toMediaItem(epoch: Long) = MediaItemEntity(
    volumeName = volumeName,
    kind = kind,
    mediaStoreId = mediaStoreId,
    relativePath = relativePath,
    displayName = displayName,
    mimeType = mimeType,
    width = width,
    height = height,
    durationMillis = durationMillis,
    timelineInstant = timelineInstant,
    dateAdded = dateAdded,
    generationModified = generationModified,
    size = size,
    accessEpoch = epoch,
    dateTakenMillis = dateTakenMillis,
)

private fun StagedMedia.toStaging(runId: String, epoch: Long) = ReconcileStagingEntity(
    runId = runId,
    volumeName = volumeName,
    kind = kind,
    mediaStoreId = mediaStoreId,
    relativePath = relativePath,
    displayName = displayName,
    mimeType = mimeType,
    width = width,
    height = height,
    durationMillis = durationMillis,
    timelineInstant = timelineInstant,
    dateAdded = dateAdded,
    generationModified = generationModified,
    size = size,
    isPending = isPending,
    isTrashed = isTrashed,
    expiresAtSeconds = expiresAtSeconds,
    generationAdded = generationAdded,
    candidateAccessEpoch = epoch,
    dateTakenMillis = dateTakenMillis,
    fileDated = fileDated,
)

internal fun StagedMedia.toTrashItem(epoch: Long, knownTrashedAtMillis: Long? = null) =
    com.mudlej.mjgallery.library.db.TrashItemEntity(
        volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height, durationMillis,
        timelineInstant, dateAdded, generationModified, size, epoch, generationAdded, expiresAtSeconds, knownTrashedAtMillis,
        dateTakenMillis = dateTakenMillis,
    )

private const val CARRY_CHUNK = 900
