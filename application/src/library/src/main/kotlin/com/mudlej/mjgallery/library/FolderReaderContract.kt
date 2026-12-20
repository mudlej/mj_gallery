package com.mudlej.mjgallery.library

import androidx.paging.PagingData
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import kotlinx.coroutines.flow.Flow

interface FolderReader {
    suspend fun open(query: FolderQuery, target: FolderTarget? = null): Either<FolderReaderFailure, FolderGeneration>
}

data class FolderQuery(
    val folder: FolderId?,
    val localeTag: String,
    val timeZoneId: String,
    val retainEmpty: Boolean = false,
    val direction: TimelineDirection = TimelineDirection.NEWEST_FIRST,
    val field: MediaSortField = MediaSortField.DATE_TAKEN,
)

enum class FolderReaderFailure {
    NOT_READY, STALE_GENERATION, DATABASE_BUSY, DATABASE_IO, DATABASE_FULL, DATABASE_UNAVAILABLE,
}

sealed interface FolderEntry {
    val stableKey: String

    data class Volume(val volumeName: String) : FolderEntry {
        override val stableKey = "volume:$volumeName"
    }

    data class Directory(val id: FolderId, val itemCount: Int, val cover: MediaTile) : FolderEntry {
        override val stableKey get() = id.stableKey
    }

    data class Media(val item: TimelinePageItem, val directItemCount: Int, val dayPosition: Int = 0) : FolderEntry {
        override val stableKey get() = item.media.key.folderMediaKey()
    }
}

data class FolderPageItem(
    val entry: FolderEntry,
    val globalOrdinal: Int,
    val presentationRevision: Long,
    val folderSortKey: ByteArray? = null,
)

sealed interface FolderTarget {
    val stableKey: String
    val fallbackOrdinal: Int

    data class Volume(val volumeName: String, override val fallbackOrdinal: Int) : FolderTarget {
        init { require(volumeName.isNotBlank() && fallbackOrdinal >= 0) }
        override val stableKey get() = "volume:$volumeName"
    }

    data class Directory(val folder: FolderId, override val fallbackOrdinal: Int) : FolderTarget {
        init { require(fallbackOrdinal >= 0) }
        override val stableKey get() = folder.stableKey
    }

    data class Media(val position: TimelinePosition, override val fallbackOrdinal: Int) : FolderTarget {
        init { require(fallbackOrdinal >= 0) }
        override val stableKey get() = position.key.folderMediaKey()
    }
}

private fun MediaKey.folderMediaKey() = "media:${volumeName.length}:$volumeName:$kind:$mediaStoreId"

class FolderGeneration(
    val query: FolderQuery,
    val presentationRevision: Long,
    val itemCount: Int,
    val resolvedTarget: FolderPageItem?,
    val initialItems: List<FolderPageItem>,
    val pages: Flow<PagingData<FolderPageItem>>,
) {
    init {
        require(itemCount >= 0 && (resolvedTarget == null) == (itemCount == 0))
        require(initialItems.size <= 60)
        require(initialItems.all { it.presentationRevision == presentationRevision && it.globalOrdinal in 0 until itemCount })
    }
}
