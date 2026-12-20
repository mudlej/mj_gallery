package com.mudlej.mjgallery.library

import androidx.room.withTransaction
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaReadContext
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.db.ExactCommit
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MutationItemEntity
import com.mudlej.mjgallery.library.db.advanceExactCommits
import com.mudlej.mjgallery.library.db.applyExactCommits
import javax.inject.Inject

internal const val MUTATION_VERIFY_CHUNK = 200

internal class MutationAuthority @Inject constructor(
    private val database: LibraryDatabase,
    private val permissions: MediaPermissionGateway,
    private val mounts: MountedVolumeGateway,
    private val mediaStore: MediaStoreGateway,
    private val gates: VolumeGateRegistry,
) {
    suspend fun source(action: MutationAction, key: MediaKey): Either<MutationSourceFailure, MutationSource> =
        gates.withVolume(key.volumeName) {
            val scope = permissions.currentScope()
            val projection = database.libraryDao().readPublishedProjection()
                ?: return@withVolume rejected(MutationReason.PROVIDER_UNAVAILABLE)
            if (scope != projection.scope || !scope.allows(key.kind)) {
                return@withVolume rejected(MutationReason.PERMISSION_LOST)
            }
            if (key.volumeName !in mounts.currentSpecificVolumes()) return@withVolume rejected(MutationReason.VOLUME_UNAVAILABLE)
            val checkpoint = projection.checkpoints.firstOrNull { it.volumeName == key.volumeName }
                ?: return@withVolume rejected(MutationReason.PROVIDER_UNAVAILABLE)
            if (!checkpoint.isTimelineReady(projection.accessEpoch)) {
                return@withVolume rejected(MutationReason.PROVIDER_UNAVAILABLE)
            }
            val exact = readStable(key, checkpoint.opaqueVersion)
            if (exact is Either.Left) return@withVolume rejected(exact.value)
            val read = (exact as Either.Right).value
            val row = read.row ?: return@withVolume rejected(MutationReason.ITEM_MISSING)
            if (!row.matches(key) || row.isPending || row.isTrashed != (action != MutationAction.TRASH)) {
                return@withVolume rejected(MutationReason.SOURCE_CHANGED)
            }
            if (permissions.currentScope() != scope ||
                key.volumeName !in mounts.currentSpecificVolumes() ||
                database.libraryDao().accessState()?.accessEpoch != projection.accessEpoch
            ) return@withVolume rejected(MutationReason.SOURCE_CHANGED)
            Either.Right(MutationSource(key, row, read.fence.opaqueVersion, projection.accessEpoch, scope.images.name, scope.videos.name))
        }

    private fun rejected(reason: MutationReason): Either.Left<MutationSourceFailure> = Either.Left(MutationSourceFailure(
        if (reason == MutationReason.SOURCE_CHANGED || reason == MutationReason.ITEM_MISSING) MutationFailure.SOURCE_CHANGED
        else MutationFailure.UNAVAILABLE, reason,
    ))

    suspend fun verify(
        action: MutationAction,
        items: List<MutationItemEntity>,
        knownTime: Long?,
        finish: (MutationItemEntity) -> MutationItemEntity = { it },
    ): List<MutationItemEntity> {
        if (items.isEmpty()) return emptyList()
        val verified = arrayOfNulls<MutationItemEntity>(items.size)
        items.withIndex().groupBy { it.value.volumeName }.values.forEach { grouped ->
            grouped.chunked(MUTATION_VERIFY_CHUNK).forEach { chunk ->
                val results = verifyChunk(action, chunk.map { it.value }, knownTime, finish)
                chunk.forEachIndexed { offset, entry -> verified[entry.index] = results[offset] }
            }
        }
        return verified.map { requireNotNull(it) }
    }

    private suspend fun verifyChunk(
        action: MutationAction,
        items: List<MutationItemEntity>,
        knownTime: Long?,
        finish: (MutationItemEntity) -> MutationItemEntity,
    ): List<MutationItemEntity> = gates.withVolume(items.first().volumeName) {
        val prepared = items.map { prepareVerify(action, it, knownTime) }
        val commits = prepared.mapNotNull { it.commit }
        database.withTransaction {
            val outcomes = database.libraryDao().applyExactCommits(commits)
            var nextOutcome = 0
            val results = prepared.map { preparedItem ->
                val commit = preparedItem.commit
                val item = if (commit == null) preparedItem.item else {
                    val outcome = outcomes[nextOutcome++]
                    if (outcome.applied) preparedItem.item else preparedItem.item.unresolved(MutationReason.PROVIDER_UNAVAILABLE)
                }
                finish(item)
            }
            database.libraryDao().advanceExactCommits(outcomes)
            database.mutationDao().updateItems(results)
            results
        }
    }

    private suspend fun prepareVerify(
        action: MutationAction,
        item: MutationItemEntity,
        knownTime: Long?,
    ): PreparedVerification {
        val key = item.key()
        val scope = permissions.currentScope()
        if (item.volumeName !in mounts.currentSpecificVolumes()) {
            return PreparedVerification(item.unresolved(MutationReason.VOLUME_UNAVAILABLE))
        }
        if (!scope.allows(key.kind)) return PreparedVerification(item.unresolved(MutationReason.PERMISSION_LOST))
        val projection = database.libraryDao().readPublishedProjection()
            ?: return PreparedVerification(item.unresolved(MutationReason.PROVIDER_UNAVAILABLE))
        if (projection.scope != scope) return PreparedVerification(item.unresolved(MutationReason.PERMISSION_LOST))
        val result = readStable(key, item.expectedVersion)
        if (result is Either.Left) return PreparedVerification(
            if (result.value == MutationReason.SOURCE_CHANGED) item.replaced() else item.unresolved(result.value))
        val read = (result as Either.Right).value
        val row = read.row
        if (permissions.currentScope() != scope || item.volumeName !in mounts.currentSpecificVolumes()) {
            return PreparedVerification(item.unresolved(MutationReason.PROVIDER_UNAVAILABLE))
        }
        val outcome = classifyMutation(action, item, row, scope)
        val checkpoint = projection.checkpoints.firstOrNull { it.volumeName == item.volumeName }
            ?: return PreparedVerification(item.unresolved(MutationReason.PROVIDER_UNAVAILABLE))
        if (outcome.status == MutationItemStatus.UNRESOLVED.name) return PreparedVerification(outcome)
        return PreparedVerification(outcome, ExactCommit(
            expectedEpoch = projection.accessEpoch,
            expectedScope = scope,
            expectedFence = checkpoint.copy(durableGeneration = read.fence.generation),
            item = row?.takeUnless { it.isPending || it.isTrashed }?.toMediaItem(projection.accessEpoch),
            keyKind = key.kind,
            keyId = key.mediaStoreId,
            trashItem = row?.takeIf { it.isTrashed && !it.isPending }
                ?.toTrashItem(projection.accessEpoch, knownTime.takeIf { outcome.status == MutationItemStatus.CHANGED.name }),
            fileDated = row?.fileDated == true,
        ))
    }

    private data class PreparedVerification(val item: MutationItemEntity, val commit: ExactCommit? = null)

    private suspend fun readStable(key: MediaKey, version: String): Either<MutationReason, StableMutationRead> {
        val before = mediaStore.currentFence(setOf(key.volumeName)).getOrNull()?.volumes?.get(key.volumeName)
            ?: return Either.Left(MutationReason.PROVIDER_UNAVAILABLE)
        if (before.opaqueVersion != version) return Either.Left(MutationReason.SOURCE_CHANGED)
        val exact = mediaStore.queryExact(key)
        if (exact is Either.Left) return Either.Left(when (exact.value) {
            is MediaStoreFailure.PermissionDenied -> MutationReason.PERMISSION_LOST
            is MediaStoreFailure.StaleSnapshot -> MutationReason.SOURCE_CHANGED
            else -> MutationReason.PROVIDER_UNAVAILABLE
        })
        val after = mediaStore.currentFence(setOf(key.volumeName)).getOrNull()?.volumes?.get(key.volumeName)
            ?: return Either.Left(MutationReason.PROVIDER_UNAVAILABLE)
        if (after.opaqueVersion != version || after.generation < before.generation) {
            return Either.Left(MutationReason.SOURCE_CHANGED)
        }
        return Either.Right(StableMutationRead((exact as Either.Right).value, after))
    }

    private data class StableMutationRead(val row: StagedMedia?, val fence: VolumeFence)
}

internal fun classifyMutation(
    action: MutationAction,
    item: MutationItemEntity,
    row: StagedMedia?,
    scope: MediaAccessScope,
): MutationItemEntity {
    if (row == null) {
        val full = when (MediaKind.valueOf(item.kind)) { MediaKind.IMAGE -> scope.images; MediaKind.VIDEO -> scope.videos } == MediaGrant.FULL
        return if (action == MutationAction.PERMANENT_DELETE && full) {
            item.copy(status = MutationItemStatus.CHANGED.name, reason = MutationReason.NONE.name)
        } else if (!full) item.unresolved(MutationReason.PERMISSION_LOST)
        else item.copy(status = MutationItemStatus.UNCHANGED.name, reason = MutationReason.ITEM_MISSING.name)
    }
    if (!row.matches(item.key()) || row.dateAdded != item.expectedDateAdded ||
        (item.expectedGenerationAdded != null && row.generationAdded != item.expectedGenerationAdded)
    ) return item.replaced()
    val changed = !row.isPending && when (action) {
        MutationAction.TRASH -> row.isTrashed
        MutationAction.RESTORE -> !row.isTrashed
        MutationAction.PERMANENT_DELETE -> false
    }
    return item.copy(
        status = if (changed) MutationItemStatus.CHANGED.name else MutationItemStatus.UNCHANGED.name,
        reason = if (changed) MutationReason.NONE.name else MutationReason.PROVIDER_DISAGREED.name,
    )
}

internal fun MutationItemEntity.key(): MediaKey =
    checkNotNull(MediaKey.create(volumeName, MediaKind.valueOf(kind), mediaStoreId).getOrNull())
internal fun MutationItemEntity.unresolved(reason: MutationReason) =
    copy(status = MutationItemStatus.UNRESOLVED.name, reason = reason.name)
internal fun MutationItemEntity.replaced() =
    copy(status = MutationItemStatus.UNCHANGED.name, reason = MutationReason.SOURCE_CHANGED.name)
internal fun MutationItemEntity.result() = MutationItemResult(key(), displayName,
    MutationItemStatus.valueOf(status), MutationReason.valueOf(reason))
internal fun StagedMedia.matches(key: MediaKey): Boolean = volumeName == key.volumeName && kind == key.kind && mediaStoreId == key.mediaStoreId
internal fun MutationSource.tile() = MediaTile(key, row.displayName, row.mimeType, row.width, row.height,
    row.durationMillis, row.timelineInstant, row.dateAdded, row.generationModified, row.size,
    readContext = if (row.isTrashed) MediaReadContext.TRASH else MediaReadContext.ACTIVE)
internal fun MutationItemEntity.matches(source: MutationSource): Boolean =
    source.key == key() && source.version == expectedVersion && source.accessEpoch == expectedEpoch &&
        source.imageGrant == imageGrant && source.videoGrant == videoGrant &&
        source.row.generationAdded == expectedGenerationAdded &&
        source.row.isTrashed == expectedTrashed && source.row.dateAdded == expectedDateAdded &&
        source.row.relativePath == relativePath

internal fun MutationSource.sameIdentity(source: MutationSource): Boolean =
    source.key == key && source.version == version && source.accessEpoch == accessEpoch &&
        source.imageGrant == imageGrant && source.videoGrant == videoGrant &&
        source.row.generationAdded == row.generationAdded && source.row.dateAdded == row.dateAdded &&
        source.row.relativePath == row.relativePath && source.row.isTrashed == row.isTrashed
