package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.db.AlbumDao
import com.mudlej.mjgallery.library.db.MediaScope
import com.mudlej.mjgallery.library.db.OrderedMediaDao
import com.mudlej.mjgallery.library.db.descendingTimelineComponent

internal class AlbumContentRows(
    private val dao: AlbumDao,
    ordered: OrderedMediaDao,
    private val album: AlbumId,
    private val revision: Long,
    direction: TimelineDirection,
    field: MediaSortField = MediaSortField.DATE_TAKEN,
) : DisplayRows {
    private val other = if (field == MediaSortField.DATE_TAKEN && direction == TimelineDirection.NEWEST_FIRST) null
        else OrderedMediaRows(ordered, MediaScope(album.volumeName, album.relativePath), field, direction, revision)

    suspend fun count(): Int = dao.contentCount(revision, album.volumeName, album.relativePath)

    override suspend fun start(limit: Int): List<SortedRow> = other?.start(limit)
        ?: dao.contentStart(revision, album.volumeName, album.relativePath, limit).map { it.sorted() }

    override suspend fun after(position: TimelinePosition, limit: Int): List<SortedRow> = other?.after(position, limit)
        ?: dao.contentAfter(revision, album.volumeName, album.relativePath, descendingTimelineComponent(position.timelineInstant),
            descendingTimelineComponent(position.dateAdded), position.key.kind,
            descendingTimelineComponent(position.key.mediaStoreId), limit).map { it.sorted() }

    override suspend fun before(position: TimelinePosition, limit: Int): List<SortedRow> = other?.before(position, limit)
        ?: dao.contentBefore(revision, album.volumeName, album.relativePath, descendingTimelineComponent(position.timelineInstant),
            descendingTimelineComponent(position.dateAdded), position.key.kind,
            descendingTimelineComponent(position.key.mediaStoreId), limit).map { it.sorted() }

    override suspend fun atOrAfter(position: TimelinePosition, limit: Int): List<SortedRow> = other?.atOrAfter(position, limit)
        ?: dao.contentAtOrAfter(revision, album.volumeName, album.relativePath, descendingTimelineComponent(position.timelineInstant),
            descendingTimelineComponent(position.dateAdded), position.key.kind,
            descendingTimelineComponent(position.key.mediaStoreId), limit).map { it.sorted() }

    suspend fun atOrdinal(ordinal: Int): SortedRow? = if (other != null) other.atOrdinal(ordinal)
        else dao.contentAtOffset(revision, album.volumeName, album.relativePath, ordinal)?.sorted()

    suspend fun exact(key: MediaKey): SortedRow? = if (other != null) other.exact(key)
        else dao.contentExact(revision, album.volumeName, album.relativePath, key.kind, key.mediaStoreId)?.sorted()

    suspend fun ordinal(position: TimelinePosition): Int = other?.ordinal(position)
        ?: dao.contentCountBefore(revision, album.volumeName, album.relativePath,
            descendingTimelineComponent(position.timelineInstant), descendingTimelineComponent(position.dateAdded),
            position.key.kind, descendingTimelineComponent(position.key.mediaStoreId))

    suspend fun orderReady(accessEpoch: Long): Boolean = other?.orderReady(accessEpoch) ?: true
}
