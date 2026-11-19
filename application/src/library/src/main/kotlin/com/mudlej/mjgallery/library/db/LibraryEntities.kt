package com.mudlej.mjgallery.library.db

import androidx.room.Entity
import androidx.room.ColumnInfo
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.mediaNameSortKey
import com.mudlej.mjgallery.domain.media.searchFold

enum class AccessPhase { EVALUATING, READY, UNAVAILABLE }
enum class ReconcileState { UNKNOWN, STAGING, RECONCILING, READY, UNAVAILABLE }
enum class TimelineSeekStatus { DIRTY, READY }

class LibraryTypeConverters {
    @TypeConverter fun grantToString(value: MediaGrant): String = value.name
    @TypeConverter fun stringToGrant(value: String): MediaGrant = MediaGrant.valueOf(value)
    @TypeConverter fun kindToString(value: MediaKind): String = value.name
    @TypeConverter fun stringToKind(value: String): MediaKind = MediaKind.valueOf(value)
    @TypeConverter fun phaseToString(value: AccessPhase): String = value.name
    @TypeConverter fun stringToPhase(value: String): AccessPhase = AccessPhase.valueOf(value)
    @TypeConverter fun reconcileStateToString(value: ReconcileState): String = value.name
    @TypeConverter fun stringToReconcileState(value: String): ReconcileState =
        ReconcileState.valueOf(value)
    @TypeConverter fun seekStatusToString(value: TimelineSeekStatus): String = value.name
    @TypeConverter fun stringToSeekStatus(value: String): TimelineSeekStatus =
        TimelineSeekStatus.valueOf(value)
}

@Entity(tableName = "access_state")
data class AccessStateEntity(
    @PrimaryKey val singletonId: Int = SINGLETON_ID,
    val imageGrant: MediaGrant,
    val videoGrant: MediaGrant,
    val accessEpoch: Long,
    val phase: AccessPhase,
    val diagnosticId: String?,
    @ColumnInfo(defaultValue = "0")
    val presentationRevision: Long = 0,
    @ColumnInfo(defaultValue = "0")
    val timelineItemCount: Int = 0,
    @ColumnInfo(defaultValue = "0")
    val albumMetadataReady: Boolean = false,
) {
    internal fun matches(expectedEpoch: Long, expectedScope: MediaAccessScope): Boolean =
        accessEpoch == expectedEpoch &&
            phase == AccessPhase.READY &&
            imageGrant == expectedScope.images &&
            videoGrant == expectedScope.videos

    internal fun nextPresentationRevision(): Long {
        check(presentationRevision < Long.MAX_VALUE) { "Presentation revision exhausted" }
        return presentationRevision + 1L
    }

    companion object { const val SINGLETON_ID = 1 }
}

@Entity(tableName = "volume_checkpoint")
data class VolumeCheckpointEntity(
    @PrimaryKey val volumeName: String,
    val opaqueVersion: String,
    val durableGeneration: Long,
    val mounted: Boolean,
    val reconcileState: ReconcileState,
    val committedAccessEpoch: Long,
) {
    internal fun isTimelineReady(accessEpoch: Long): Boolean =
        committedAccessEpoch == accessEpoch && mounted && reconcileState == ReconcileState.READY

    internal fun presentationAt(accessEpoch: Long): CheckpointPresentation? =
        takeIf { committedAccessEpoch == accessEpoch }
            ?.let { CheckpointPresentation(volumeName, mounted, reconcileState) }
}

internal data class CheckpointPresentation(
    val volumeName: String,
    val mounted: Boolean,
    val reconcileState: ReconcileState,
)

@Entity(
    tableName = "media_item",
    primaryKeys = ["volumeName", "kind", "mediaStoreId"],
    indices = [
        Index(
            name = "index_media_item_active_timeline",
            value = ["accessEpoch", "timelineInstant", "dateAdded", "volumeName", "kind", "mediaStoreId"],
            orders = [Index.Order.ASC, Index.Order.DESC, Index.Order.DESC, Index.Order.ASC, Index.Order.ASC, Index.Order.DESC],
        ),
        Index(
            name = "index_media_item_active_album",
            value = [
                "accessEpoch",
                "volumeName",
                "relativePath",
                "timelineSortInstant",
                "dateAddedSortValue",
                "kind",
                "mediaStoreIdSortValue",
            ],
        ),
        Index(
            name = "index_media_item_album_added",
            value = ["accessEpoch", "volumeName", "relativePath", "dateAddedSortValue", "timelineSortInstant", "kind",
                "mediaStoreIdSortValue"],
        ),
        Index(
            name = "index_media_item_album_name",
            value = ["accessEpoch", "volumeName", "relativePath", "nameSortKey", "kind", "mediaStoreIdSortValue"],
        ),
        Index(
            name = "index_media_item_album_size",
            value = ["accessEpoch", "volumeName", "relativePath", "size", "kind", "mediaStoreIdSortValue"],
        ),
        Index(
            name = "index_media_item_timeline_added",
            value = ["accessEpoch", "dateAddedSortValue", "timelineSortInstant", "volumeName", "kind", "mediaStoreIdSortValue"],
        ),
        Index(
            name = MEDIA_SEARCH_INDEX,
            value = ["accessEpoch", "timelineSortInstant", "dateAddedSortValue", "volumeName", "kind", "mediaStoreIdSortValue",
                "displayNameSearch", "relativePath"],
        ),
        Index(
            name = "index_media_item_active_timeline_seek",
            value = [
                "accessEpoch",
                "timelineSortInstant",
                "dateAddedSortValue",
                "volumeName",
                "kind",
                "mediaStoreIdSortValue",
            ],
        ),
    ],
)
data class MediaItemEntity(
    val volumeName: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
    val relativePath: String? = null,
    val displayName: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val durationMillis: Long,
    val timelineInstant: Long,
    val dateAdded: Long,
    val generationModified: Long,
    val size: Long,
    val accessEpoch: Long,
    @ColumnInfo(defaultValue = "0")
    val timelineSortInstant: Long = descendingTimelineComponent(timelineInstant),
    @ColumnInfo(defaultValue = "0")
    val dateAddedSortValue: Long = descendingTimelineComponent(dateAdded),
    @ColumnInfo(defaultValue = "0")
    val mediaStoreIdSortValue: Long = descendingTimelineComponent(mediaStoreId),
    @ColumnInfo(defaultValue = "''")
    val nameSortKey: String = mediaNameSortKey(displayName),
    val dateTakenMillis: Long? = null,
    @ColumnInfo(defaultValue = "''")
    val displayNameSearch: String = searchFold(displayName),
) {
    init {
        require(timelineSortInstant == descendingTimelineComponent(timelineInstant))
        require(dateAddedSortValue == descendingTimelineComponent(dateAdded))
        require(mediaStoreIdSortValue == descendingTimelineComponent(mediaStoreId))
    }
}

@Entity(tableName = "timeline_seek_state")
data class TimelineSeekStateEntity(
    @PrimaryKey val singletonId: Int = AccessStateEntity.SINGLETON_ID,
    val presentationRevision: Long,
    val accessEpoch: Long,
    val itemCount: Int,
    val stride: Int,
    val status: TimelineSeekStatus,
)

@Entity(
    tableName = "timeline_seek_anchor",
    indices = [
        Index(
            name = "index_timeline_seek_anchor_position",
            value = [
                "presentationRevision",
                "accessEpoch",
                "timelineSortInstant",
                "dateAddedSortValue",
                "volumeName",
                "kind",
                "mediaStoreIdSortValue",
            ],
        ),
        Index(
            name = "index_timeline_seek_anchor_ordinal",
            value = ["presentationRevision", "accessEpoch", "ordinal"],
        ),
    ],
)
data class TimelineSeekAnchorEntity(
    @PrimaryKey val ordinal: Int,
    val presentationRevision: Long,
    val accessEpoch: Long,
    val timelineInstant: Long,
    val dateAdded: Long,
    val volumeName: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
    val timelineSortInstant: Long = descendingTimelineComponent(timelineInstant),
    val dateAddedSortValue: Long = descendingTimelineComponent(dateAdded),
    val mediaStoreIdSortValue: Long = descendingTimelineComponent(mediaStoreId),
) {
    init {
        require(timelineSortInstant == descendingTimelineComponent(timelineInstant))
        require(dateAddedSortValue == descendingTimelineComponent(dateAdded))
        require(mediaStoreIdSortValue == descendingTimelineComponent(mediaStoreId))
    }
}

@Entity(tableName = "timeline_day_state")
data class TimelineDayStateEntity(
    @PrimaryKey val singletonId: Int = AccessStateEntity.SINGLETON_ID,
    val presentationRevision: Long,
    val accessEpoch: Long,
    val itemCount: Int,
    val baseRevision: Long,
    val status: TimelineSeekStatus,
)

@Entity(
    tableName = "timeline_day_aggregate",
    indices = [Index(value = ["changedRevision"])],
)
data class TimelineDayAggregateEntity(
    @PrimaryKey val epochDay: Long,
    val itemCount: Int,
    val changedRevision: Long,
)

@Entity(
    tableName = "reconcile_staging",
    primaryKeys = ["runId", "volumeName", "kind", "mediaStoreId"],
    indices = [Index(value = ["runId", "volumeName", "kind", "seenInFinalFence"])],
)
data class ReconcileStagingEntity(
    val runId: String,
    val volumeName: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
    val relativePath: String? = null,
    val displayName: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val durationMillis: Long,
    val timelineInstant: Long,
    val dateAdded: Long,
    val generationModified: Long,
    val size: Long,
    @ColumnInfo(defaultValue = "0")
    val isPending: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val isTrashed: Boolean = false,
    val expiresAtSeconds: Long? = null,
    val generationAdded: Long? = null,
    val trashedAtMillis: Long? = null,
    @ColumnInfo(defaultValue = "''") val displayNameSearch: String = searchFold(displayName),
    @ColumnInfo(defaultValue = "''") val displayNameTurkic: String = "",
    val candidateAccessEpoch: Long,
    val seenInFinalFence: Boolean = false,
    @ColumnInfo(defaultValue = "''") val nameSortKey: String = mediaNameSortKey(displayName),
    val dateTakenMillis: Long? = null,
    @ColumnInfo(defaultValue = "0") val fileDated: Boolean = false,
)

data class PublishedProjection(
    val scope: com.mudlej.mjgallery.domain.media.MediaAccessScope,
    val accessEpoch: Long,
    val presentationRevision: Long,
    val checkpoints: List<VolumeCheckpointEntity>,
    val itemCount: Int,
    val albumMetadataReady: Boolean,
    val trashInitialized: Boolean = true,
)

data class TimelinePresentationSnapshot(
    val imageGrant: MediaGrant,
    val videoGrant: MediaGrant,
    val accessEpoch: Long,
    val phase: AccessPhase,
    val diagnosticId: String?,
    val presentationRevision: Long,
    val itemCount: Int,
    val albumMetadataReady: Boolean,
) {
    val scope: com.mudlej.mjgallery.domain.media.MediaAccessScope
        get() = com.mudlej.mjgallery.domain.media.MediaAccessScope(imageGrant, videoGrant)
}

data class MediaIdentityRow(
    val kind: MediaKind,
    val mediaStoreId: Long,
    val timelineInstant: Long,
)

data class MediaTileRow(
    val volumeName: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
    val displayName: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val durationMillis: Long,
    val timelineInstant: Long,
    val dateAdded: Long,
    val generationModified: Long,
    val size: Long,
)

data class TimelinePageRow(
    val volumeName: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
    val displayName: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val durationMillis: Long,
    val timelineInstant: Long,
    val dateAdded: Long,
    val generationModified: Long,
    val size: Long,
)

data class AlbumSummaryRow(
    val volumeName: String,
    val relativePath: String,
    val itemCount: Int,
    val newestTimelineInstant: Long,
    val pinRank: Int,
    val coverKind: MediaKind,
    val coverMediaStoreId: Long,
    val coverDisplayName: String,
    val coverMimeType: String,
    val coverWidth: Int,
    val coverHeight: Int,
    val coverDurationMillis: Long,
    val coverTimelineInstant: Long,
    val coverDateAdded: Long,
    val coverGenerationModified: Long,
    val coverSize: Long,
)

data class AlbumIdentityRow(
    val volumeName: String,
    val relativePath: String,
)

data class TimelineSeekRow(
    val volumeName: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
    val timelineInstant: Long,
    val dateAdded: Long,
)

data class CanonicalTimelineChangeRow(
    val previousTimelineInstant: Long?,
    val nextTimelineInstant: Long?,
)

internal fun descendingTimelineComponent(value: Long): Long {
    require(value >= 0L)
    return Long.MAX_VALUE - value
}
