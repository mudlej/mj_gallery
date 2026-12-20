package com.mudlej.mjgallery.library.db

import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.allows

internal data class ExactCommit(
    val expectedEpoch: Long,
    val expectedScope: MediaAccessScope,
    val expectedFence: VolumeCheckpointEntity,
    val item: MediaItemEntity?,
    val keyKind: MediaKind,
    val keyId: Long,
    val trashItem: TrashItemEntity? = null,
    val fileDated: Boolean = false,
)

internal data class ExactCommitOutcome(
    val applied: Boolean,
    val trashChanged: Boolean = false,
    val presentationChanged: Boolean = false,
    val previousTimelineInstant: Long? = null,
    val nextTimelineInstant: Long? = null,
)

internal suspend fun LibraryProjectionDao.applyExactCommits(commits: List<ExactCommit>): List<ExactCommitOutcome> =
    commits.map { applyExactCommit(it) }

internal suspend fun LibraryProjectionDao.advanceExactCommits(outcomes: List<ExactCommitOutcome>) {
    val applied = outcomes.filter { it.applied }
    if (applied.any { it.trashChanged }) advanceTrashRevision()
    if (applied.any { it.presentationChanged }) {
        publishMissingFolderSortKeys()
        val previous = applied.filter { it.presentationChanged }.mapNotNull { it.previousTimelineInstant }
        val next = applied.filter { it.presentationChanged }.mapNotNull { it.nextTimelineInstant }
        if (previous.isNotEmpty() || next.isNotEmpty()) {
            advancePresentationRevisionTransaction(TimelineDayAdvance.Delta(previous, next))
        }
    }
}

private suspend fun LibraryProjectionDao.applyExactCommit(commit: ExactCommit): ExactCommitOutcome {
    val access = accessState()
    val checkpoint = checkpoint(commit.expectedFence.volumeName)
    if (
        access?.matches(commit.expectedEpoch, commit.expectedScope) != true ||
        checkpoint == null ||
        !checkpoint.mounted ||
        checkpoint.reconcileState != ReconcileState.READY ||
        checkpoint.opaqueVersion != commit.expectedFence.opaqueVersion ||
        checkpoint.durableGeneration > commit.expectedFence.durableGeneration ||
        !commit.expectedScope.allows(commit.keyKind)
    ) return ExactCommitOutcome(applied = false)
    require(commit.item == null || commit.trashItem == null)
    val volumeName = commit.expectedFence.volumeName
    val previousTrash = trashItem(volumeName, commit.keyKind, commit.keyId)
    val existing = mediaItem(volumeName, commit.keyKind, commit.keyId)
    val nextTrash = commit.trashItem?.let { candidate ->
        require(candidate.volumeName == volumeName && candidate.kind == commit.keyKind &&
            candidate.mediaStoreId == commit.keyId && candidate.accessEpoch == commit.expectedEpoch)
        candidate.copy(trashedAtMillis = candidate.trashedAtMillis ?: previousTrash?.takeIf {
            it.generationModified == candidate.generationModified && it.generationAdded == candidate.generationAdded && it.expiresAtSeconds == candidate.expiresAtSeconds
        }?.trashedAtMillis).carriedFrom(existing, previousTrash, commit.fileDated)
    }
    val trashChanged = nextTrash != previousTrash
    if (nextTrash == null) deleteTrashItem(volumeName, commit.keyKind, commit.keyId)
    else if (trashChanged) upsertTrashItem(nextTrash.copy(dateUnknown = if (nextTrash.trashedAtMillis == null) 1 else 0))
    val next = commit.item?.carriedFrom(existing, previousTrash, commit.fileDated)?.contentFrom(existing)
    val previous = existing?.takeIf { it.accessEpoch == commit.expectedEpoch && !it.hidden() }?.timelineInstant
    val presentationChanged = if (next == null) {
        existing?.accessEpoch == commit.expectedEpoch
    } else {
        require(
            next.volumeName == volumeName &&
                next.kind == commit.keyKind &&
                next.mediaStoreId == commit.keyId &&
                next.accessEpoch == commit.expectedEpoch,
        )
        existing?.copy(nameSortKey = next.nameSortKey) != next
    }
    if (next == null && existing != null) {
        deleteMediaItem(volumeName, commit.keyKind, commit.keyId)
    } else if (next != null && presentationChanged) {
        upsertMediaItem(next)
    }
    if (next == null && commit.trashItem == null) {
        upsertExactTombstone(ExactTombstoneEntity(volumeName, commit.keyKind, commit.keyId, commit.expectedFence.durableGeneration))
    }
    val shown = next?.takeIf { !it.hidden() }?.timelineInstant
    return ExactCommitOutcome(
        applied = true,
        trashChanged = trashChanged,
        presentationChanged = presentationChanged,
        previousTimelineInstant = previous.takeIf { presentationChanged },
        nextTimelineInstant = shown.takeIf { presentationChanged },
    )
}
