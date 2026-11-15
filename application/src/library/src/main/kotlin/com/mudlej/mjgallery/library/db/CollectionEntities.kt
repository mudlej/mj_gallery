package com.mudlej.mjgallery.library.db

import androidx.room.Entity
import androidx.room.ColumnInfo
import androidx.room.Index
import androidx.room.PrimaryKey
import com.mudlej.mjgallery.domain.media.MediaKind

@Entity(
    tableName = "album_aggregate",
    primaryKeys = ["volumeName", "relativePath"],
    indices = [
        Index(
            name = "index_album_aggregate_catalog_order",
            value = [
                "pinRank",
                "coverTimelineSortInstant",
                "volumeName",
                "relativePath",
            ],
        ),
    ],
)
data class AlbumAggregateEntity(
    val volumeName: String,
    val relativePath: String,
    val itemCount: Int,
    val pinRank: Int,
    val coverTimelineSortInstant: Long,
    val coverDateAddedSortValue: Long,
    val coverKind: MediaKind,
    val coverMediaStoreId: Long,
    val coverMediaStoreIdSortValue: Long,
)

@Entity(tableName = "collection_projection_control")
data class CollectionProjectionControlEntity(
    @PrimaryKey val singletonId: Int = 1,
    val triggersEnabled: Boolean,
    @ColumnInfo(defaultValue = "1") val cachedRebuildAllowed: Boolean = true,
    @ColumnInfo(defaultValue = "''") val sortKeyVersion: String = "",
    @ColumnInfo(defaultValue = "''") val mediaNameKeyVersion: String = "",
)

@Entity(
    tableName = "folder_node",
    primaryKeys = ["volumeName", "relativePath"],
    indices = [Index(name = "index_folder_node_parent", value = ["volumeName", "parentPath"])],
)
data class FolderNodeEntity(
    val volumeName: String,
    val relativePath: String,
    val parentPath: String?,
    val displayName: String,
    val itemCount: Int,
    val directItemCount: Int,
)

@Entity(
    tableName = "folder_membership",
    primaryKeys = ["folderVolumeName", "folderRelativePath", "kind", "mediaStoreId"],
    indices = [
        Index(
            name = "index_folder_membership_cover_order",
            value = [
                "folderVolumeName",
                "folderRelativePath",
                "timelineSortInstant",
                "dateAddedSortValue",
                "kind",
                "mediaStoreIdSortValue",
            ],
        ),
        Index(
            name = "index_folder_membership_media",
            value = ["folderVolumeName", "kind", "mediaStoreId"],
        ),
    ],
)
data class FolderMembershipEntity(
    val folderVolumeName: String,
    val folderRelativePath: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
    val timelineSortInstant: Long,
    val dateAddedSortValue: Long,
    val mediaStoreIdSortValue: Long,
    val direct: Boolean,
)

@Entity(
    tableName = "folder_sort_key",
    primaryKeys = ["volumeName", "relativePath"],
    indices = [
        Index(
            name = "index_folder_sort_key_en",
            value = ["volumeName", "parentPath", "englishKey", "relativePath"],
        ),
        Index(
            name = "index_folder_sort_key_ar",
            value = ["volumeName", "parentPath", "arabicKey", "relativePath"],
        ),
    ],
)
data class FolderSortKeyEntity(
    val volumeName: String,
    val relativePath: String,
    val parentPath: String?,
    val englishKey: ByteArray,
    val arabicKey: ByteArray,
    val keysReady: Boolean,
    val keyVersion: String,
)

data class FolderSortKeyInput(
    val volumeName: String,
    val relativePath: String,
    val parentPath: String?,
    val displayName: String,
)

data class FolderSectionRow(
    val volumeName: String,
    val childCount: Int,
    val directItemCount: Int,
)

data class FolderChildPageRow(
    val volumeName: String,
    val relativePath: String,
    val itemCount: Int,
    val englishKey: ByteArray,
    val arabicKey: ByteArray,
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
