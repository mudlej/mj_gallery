package com.mudlej.mjgallery.library.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.mediaNameSortKey

@Entity(tableName = "trash_item", primaryKeys = ["volumeName", "kind", "mediaStoreId"],
    indices = [
        Index(name = "index_trash_newest", value = ["accessEpoch", "dateUnknown", "trashedAtMillis", "volumeName", "kind", "mediaStoreId"],
            orders = [Index.Order.ASC, Index.Order.ASC, Index.Order.DESC, Index.Order.ASC, Index.Order.ASC, Index.Order.ASC]),
        Index(name = "index_trash_oldest", value = ["accessEpoch", "dateUnknown", "trashedAtMillis", "volumeName", "kind", "mediaStoreId"]),
    ])
data class TrashItemEntity(
    val volumeName: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
    val relativePath: String?,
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
    val generationAdded: Long?,
    val expiresAtSeconds: Long?,
    val trashedAtMillis: Long?,
    val displayNameSearch: String = trashSearchName(displayName),
    val displayNameTurkic: String = trashSearchName(displayName, true),
    val dateUnknown: Int = if (trashedAtMillis == null) 1 else 0,
    val dateTakenMillis: Long? = null,
    @ColumnInfo(defaultValue = "''") val nameSortKey: String = mediaNameSortKey(displayName),
)

@Entity(tableName = "trash_state")
data class TrashStateEntity(@PrimaryKey val singletonId: Int = 1, val initialized: Boolean = false, val revision: Long = 0)

internal fun trashSearchName(name: String, turkic: Boolean = false): String =
    java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFKC).lowercase(
        if (turkic) java.util.Locale.forLanguageTag("tr") else java.util.Locale.ROOT,
    )
