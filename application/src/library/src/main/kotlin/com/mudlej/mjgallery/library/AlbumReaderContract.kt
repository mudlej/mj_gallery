package com.mudlej.mjgallery.library

import androidx.paging.PagingData
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow

interface AlbumReader {
    suspend fun openCatalog(
        target: AlbumCatalogTarget? = null,
    ): Either<AlbumReaderFailure, AlbumCatalogGeneration>

    suspend fun openAlbum(
        album: AlbumId,
        timeZoneId: String,
        target: AlbumContentTarget = AlbumContentTarget.Start,
        direction: TimelineDirection = TimelineDirection.NEWEST_FIRST,
        field: MediaSortField = MediaSortField.DATE_TAKEN,
    ): Either<AlbumReaderFailure, AlbumContentGeneration>

    suspend fun catalogAlbumIds(revision: Long): Either<AlbumReaderFailure, List<AlbumId>>

    suspend fun albumDays(album: AlbumId, timeZoneId: String,
        field: MediaSortField = MediaSortField.DATE_TAKEN): Either<AlbumReaderFailure, TimelineDayIndex>
}

interface AlbumDetailsReader {
    suspend fun details(album: AlbumId): Either<AlbumReaderFailure, AlbumDetails>
}

data class AlbumDetails(
    val album: AlbumId,
    val photos: Int,
    val videos: Int,
    val totalBytes: Long,
    val oldestInstant: Long?,
    val newestInstant: Long?,
) {
    val items: Int get() = photos + videos
}

interface AlbumWarmupReader {
    suspend fun firstPage(album: AlbumId, revision: Long, direction: TimelineDirection = TimelineDirection.NEWEST_FIRST,
        field: MediaSortField = MediaSortField.DATE_TAKEN): Either<AlbumReaderFailure, List<MediaTile>>
    suspend fun neighbors(album: AlbumId, revision: Long, anchor: TimelinePosition, side: PreviewNeighborSide, limit: Int,
        direction: TimelineDirection = TimelineDirection.NEWEST_FIRST,
        field: MediaSortField = MediaSortField.DATE_TAKEN): Either<AlbumReaderFailure, List<MediaTile>>
}

enum class AlbumReaderFailure {
    NOT_READY,
    METADATA_BACKFILL_REQUIRED,
    STALE_GENERATION,
    DATABASE_BUSY,
    DATABASE_IO,
    DATABASE_FULL,
    DATABASE_UNAVAILABLE,
}

data class AlbumSummary(
    val id: AlbumId,
    val itemCount: Int,
    val newestTimelineInstant: Long,
    val pinned: Boolean,
    val cover: MediaTile,
)

data class AlbumCatalogItem(
    val summary: AlbumSummary,
    val globalOrdinal: Int,
    val presentationRevision: Long,
    val catalogPosition: AlbumCatalogPosition = AlbumCatalogPosition(
        if (summary.pinned) 0 else 2,
        summary.newestTimelineInstant,
        summary.id,
    ),
)

data class AlbumCatalogPosition(
    val pinRank: Int,
    val newestTimelineInstant: Long,
    val album: AlbumId,
)

data class AlbumCatalogTarget(
    val album: AlbumId,
    val fallbackOrdinal: Int,
    val previousPosition: AlbumCatalogPosition? = null,
) {
    init {
        require(fallbackOrdinal >= 0)
    }
}

class AlbumCatalogGeneration(
    val presentationRevision: Long,
    val itemCount: Int,
    val resolvedTarget: AlbumCatalogItem?,
    val pages: Flow<PagingData<AlbumCatalogItem>>,
    val initialItems: List<AlbumCatalogItem> = emptyList(),
) {
    init {
        require(itemCount >= 0)
        require((resolvedTarget == null) == (itemCount == 0))
        require(initialItems.size <= 60)
        require(initialItems.all { it.presentationRevision == presentationRevision && it.globalOrdinal in 0 until itemCount })
    }
}

sealed interface AlbumContentTarget {
    data object Start : AlbumContentTarget

    data class Ordinal(val value: Int) : AlbumContentTarget

    data class Fraction(val value: Double) : AlbumContentTarget {
        init { require(value in 0.0..1.0) }
    }

    data class Media(
        val position: TimelinePosition,
        val fallbackOrdinal: Int,
    ) : AlbumContentTarget {
        init {
            require(fallbackOrdinal >= 0)
        }
    }
}

data class AlbumResolvedMedia(
    val position: TimelinePosition,
    val globalOrdinal: Int,
)

class AlbumContentGeneration(
    val album: AlbumId,
    val timeZoneId: String,
    val presentationRevision: Long,
    val itemCount: Int,
    val resolvedTarget: AlbumResolvedMedia?,
    val pages: Flow<PagingData<TimelinePageItem>>,
    val initialItems: List<TimelinePageItem> = emptyList(),
) {
    init {
        ZoneId.of(timeZoneId)
        require(itemCount >= 0)
        require((resolvedTarget == null) == (itemCount == 0))
        require(initialItems.size <= 60)
        require(initialItems.all { it.presentationRevision == presentationRevision && it.globalOrdinal in 0 until itemCount })
    }
}
