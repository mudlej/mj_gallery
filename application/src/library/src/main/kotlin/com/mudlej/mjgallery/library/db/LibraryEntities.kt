package com.mudlej.mjgallery.library.db

import androidx.room.Entity
import androidx.room.ColumnInfo
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind

enum class AccessPhase { EVALUATING, READY, UNAVAILABLE }
enum class ReconcileState { UNKNOWN, STAGING, RECONCILING, READY, UNAVAILABLE }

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
}

@Entity(tableName = "access_state")
data class AccessStateEntity(
    @PrimaryKey val singletonId: Int = SINGLETON_ID,
    val imageGrant: MediaGrant,
    val videoGrant: MediaGrant,
    val accessEpoch: Long,
    val phase: AccessPhase,
    val diagnosticId: String?,
) {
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
    ],
)
data class MediaItemEntity(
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
    val accessEpoch: Long,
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
    val candidateAccessEpoch: Long,
    val seenInFinalFence: Boolean = false,
)

data class PublishedProjection(
    val scope: com.mudlej.mjgallery.domain.media.MediaAccessScope,
    val accessEpoch: Long,
    val checkpoints: List<VolumeCheckpointEntity>,
    val itemCount: Int,
)

data class MediaIdentityRow(
    val kind: MediaKind,
    val mediaStoreId: Long,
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

data class TimelineDayRow(
    val timelineInstant: Long,
    val itemCount: Int,
)
