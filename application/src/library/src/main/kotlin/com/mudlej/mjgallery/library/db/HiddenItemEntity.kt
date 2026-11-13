package com.mudlej.mjgallery.library.db

import androidx.room.Entity
import com.mudlej.mjgallery.domain.media.MediaKind

@Entity(tableName = "hidden_item", primaryKeys = ["volumeName", "kind", "mediaStoreId"])
data class HiddenItemEntity(
    val volumeName: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
    val dateAdded: Long,
    val hiddenAtMillis: Long,
)

internal const val NOT_HIDDEN = """
    AND NOT EXISTS (SELECT 1 FROM hidden_item AS h WHERE h.volumeName = m.volumeName
        AND h.kind = m.kind AND h.mediaStoreId = m.mediaStoreId AND h.dateAdded = m.dateAdded)
"""
