package com.mudlej.mjgallery.library.db

import androidx.room.Dao
import androidx.room.Query
import com.mudlej.mjgallery.domain.media.MediaKind

@Dao
interface AlbumDao {
    @Query(
        """
        SELECT imageGrant, videoGrant, accessEpoch, phase, diagnosticId,
               presentationRevision, timelineItemCount AS itemCount, albumMetadataReady
        FROM access_state WHERE singletonId = 1
        """,
    )
    suspend fun presentationSnapshot(): TimelinePresentationSnapshot?

    @Query(AlbumSql.CATALOG_COUNT)
    suspend fun catalogCount(expectedRevision: Long): Int

    @Query(AlbumSql.CATALOG_IDENTITIES)
    suspend fun catalogIdentities(expectedRevision: Long): List<AlbumIdentityRow>

    @Query(AlbumSql.CATALOG_START)
    suspend fun catalogStart(expectedRevision: Long, limit: Int): List<AlbumSummaryRow>

    @Query(AlbumSql.CATALOG_AFTER)
    suspend fun catalogAfter(
        expectedRevision: Long,
        pinRank: Int,
        coverTimelineSortInstant: Long,
        volumeName: String,
        relativePath: String,
        limit: Int,
    ): List<AlbumSummaryRow>

    @Query(AlbumSql.CATALOG_BEFORE)
    suspend fun catalogBefore(
        expectedRevision: Long,
        pinRank: Int,
        coverTimelineSortInstant: Long,
        volumeName: String,
        relativePath: String,
        limit: Int,
    ): List<AlbumSummaryRow>

    @Query(AlbumSql.CATALOG_EXACT)
    suspend fun catalogExact(
        expectedRevision: Long,
        volumeName: String,
        relativePath: String,
    ): AlbumSummaryRow?

    @Query(AlbumSql.CATALOG_ORDINAL)
    suspend fun catalogOrdinal(
        expectedRevision: Long,
        pinRank: Int,
        coverTimelineSortInstant: Long,
        volumeName: String,
        relativePath: String,
    ): Int

    @Query(AlbumSql.CONTENT_COUNT)
    suspend fun contentCount(expectedRevision: Long, volumeName: String, relativePath: String): Int

    @Query(AlbumSql.CONTENT_DETAILS)
    suspend fun contentDetails(expectedRevision: Long, volumeName: String, relativePath: String): AlbumDetailsRow

    @Query(AlbumSql.CONTENT_START)
    suspend fun contentStart(
        expectedRevision: Long,
        volumeName: String,
        relativePath: String,
        limit: Int,
    ): List<TimelinePageRow>

    @Query(AlbumSql.CONTENT_AFTER)
    suspend fun contentAfter(
        expectedRevision: Long,
        volumeName: String,
        relativePath: String,
        timelineSortInstant: Long,
        dateAddedSortValue: Long,
        kind: MediaKind,
        mediaStoreIdSortValue: Long,
        limit: Int,
    ): List<TimelinePageRow>

    @Query(AlbumSql.CONTENT_AT_OR_AFTER)
    suspend fun contentAtOrAfter(
        expectedRevision: Long,
        volumeName: String,
        relativePath: String,
        timelineSortInstant: Long,
        dateAddedSortValue: Long,
        kind: MediaKind,
        mediaStoreIdSortValue: Long,
        limit: Int,
    ): List<TimelinePageRow>

    @Query(AlbumSql.CONTENT_BEFORE)
    suspend fun contentBefore(
        expectedRevision: Long,
        volumeName: String,
        relativePath: String,
        timelineSortInstant: Long,
        dateAddedSortValue: Long,
        kind: MediaKind,
        mediaStoreIdSortValue: Long,
        limit: Int,
    ): List<TimelinePageRow>

    @Query(AlbumSql.CONTENT_EXACT)
    suspend fun contentExact(
        expectedRevision: Long,
        volumeName: String,
        relativePath: String,
        kind: MediaKind,
        mediaStoreId: Long,
    ): TimelinePageRow?

    @Query(AlbumSql.CONTENT_EXACT_IDS)
    suspend fun contentExactIds(
        expectedRevision: Long,
        volumeName: String,
        relativePath: String,
        kind: MediaKind,
        mediaStoreIds: List<Long>,
    ): List<TimelinePageRow>

    @Query(AlbumSql.CONTENT_AT_OFFSET)
    suspend fun contentAtOffset(expectedRevision: Long, volumeName: String, relativePath: String, offset: Int): TimelinePageRow?

    @Query(AlbumSql.DAY_START)
    suspend fun dayStart(expectedRevision: Long, volumeName: String, relativePath: String, limit: Int): List<AlbumDayRow>

    @Query(AlbumSql.DAY_AFTER)
    suspend fun dayAfter(expectedRevision: Long, volumeName: String, relativePath: String,
        timelineSortInstant: Long, dateAddedSortValue: Long, kind: MediaKind, mediaStoreIdSortValue: Long,
        limit: Int): List<AlbumDayRow>

    @Query(AlbumSql.CONTENT_COUNT_BEFORE)
    suspend fun contentCountBefore(
        expectedRevision: Long,
        volumeName: String,
        relativePath: String,
        timelineSortInstant: Long,
        dateAddedSortValue: Long,
        kind: MediaKind,
        mediaStoreIdSortValue: Long,
    ): Int

    @Query(
        """
        SELECT relativePath, timelineInstant, dateAdded, size, nameSortKey
        FROM media_item
        WHERE volumeName = :volumeName AND kind = :kind AND mediaStoreId = :mediaStoreId
        LIMIT 1
        """,
    )
    suspend fun placeRow(volumeName: String, kind: MediaKind, mediaStoreId: Long): AlbumPlaceRow?
}

data class AlbumDayRow(val timelineInstant: Long, val timelineSortInstant: Long, val dateAddedSortValue: Long,
    val kind: MediaKind, val mediaStoreIdSortValue: Long)

data class AlbumDetailsRow(val photos: Int, val videos: Int, val bytes: Long, val oldestInstant: Long?, val newestInstant: Long?)

data class AlbumPlaceRow(
    val relativePath: String?,
    val timelineInstant: Long,
    val dateAdded: Long,
    val size: Long,
    val nameSortKey: String,
)
