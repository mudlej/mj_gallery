package com.mudlej.mjgallery.library.db

internal fun MediaItemEntity.carriedFrom(indexed: MediaItemEntity?, trashed: TrashItemEntity?, fileDated: Boolean): MediaItemEntity =
    carried(dateAdded, generationModified, dateTakenMillis, timelineInstant, indexed, trashed, fileDated)
        ?.let { copy(timelineInstant = it, timelineSortInstant = descendingTimelineComponent(it)) } ?: this

internal fun TrashItemEntity.carriedFrom(indexed: MediaItemEntity?, trashed: TrashItemEntity?, fileDated: Boolean): TrashItemEntity =
    carried(dateAdded, generationModified, dateTakenMillis, timelineInstant, indexed, trashed, fileDated)
        ?.let { copy(timelineInstant = it) } ?: this

private fun carried(
    dateAdded: Long,
    generation: Long,
    taken: Long?,
    instant: Long,
    indexed: MediaItemEntity?,
    trashed: TrashItemEntity?,
    fileDated: Boolean,
): Long? {
    if (fileDated) return null
    fun carries(previousAdded: Long, previousGeneration: Long, previousTaken: Long?) = previousAdded == dateAdded &&
        (previousGeneration == generation || previousTaken == taken)
    val previous = indexed?.takeIf { carries(it.dateAdded, it.generationModified, it.dateTakenMillis) }?.timelineInstant
        ?: trashed?.takeIf { carries(it.dateAdded, it.generationModified, it.dateTakenMillis) }?.timelineInstant
    return previous?.takeIf { it != instant }
}
