package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.paging.PagingData
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.FolderEntry
import com.mudlej.mjgallery.library.FolderPageItem
import com.mudlej.mjgallery.library.FolderQuery
import com.mudlej.mjgallery.library.FolderTarget
import com.mudlej.mjgallery.library.LibraryVisibility
import kotlinx.coroutines.flow.Flow

internal data class FolderIdentity(val sequence: Long, val query: FolderQuery, val revision: Long)
internal data class FolderPagingItem(val identity: FolderIdentity, val item: FolderPageItem)
internal data class FolderViewport(val target: FolderTarget, val pixelOffset: Int, val dayHeader: Boolean = false)
internal data class FoldersPresentation(val state: FoldersState, val pages: Flow<PagingData<FolderPagingItem>>)

internal sealed interface FoldersState {
    data object Opening : FoldersState
    data object Loading : FoldersState
    data class PermissionRequired(val scope: MediaAccessScope) : FoldersState
    data class Empty(val scope: MediaAccessScope) : FoldersState
    data object Unavailable : FoldersState
    data class Redirect(val folder: FolderId?, val requestId: Long) : FoldersState
    data class Content(
        val identity: FolderIdentity,
        val scope: MediaAccessScope,
        val visibility: LibraryVisibility?,
        val itemCount: Int,
        val anchor: FolderViewport,
        val initialItems: List<FolderPagingItem>,
        val refreshing: Boolean = false,
        val outdated: Boolean = false,
        val refreshFailed: Boolean = false,
        val previousViewport: FolderViewport? = null,
    ) : FoldersState
}

internal fun FolderPageItem.target() = FolderTarget(
    stableKey = entry.stableKey,
    fallbackOrdinal = globalOrdinal,
    mediaPosition = (entry as? FolderEntry.Media)?.item?.position,
    folder = (entry as? FolderEntry.Directory)?.id,
    volumeName = (entry as? FolderEntry.Volume)?.volumeName,
)

internal fun SavedStateHandle.folderViewport(): FolderViewport? {
    val key = get<String>("folders.key") ?: return null
    val ordinal = get<Int>("folders.ordinal")?.takeIf { it >= 0 } ?: return null
    val offset = get<Int>("folders.offset") ?: return null
    val volume = get<String>("folders.media.volume")
    val kind = get<String>("folders.media.kind")?.let { name -> MediaKind.entries.firstOrNull { it.name == name } }
    val id = get<Long>("folders.media.id")
    val instant = get<Long>("folders.media.instant")
    val added = get<Long>("folders.media.added")
    val position = if (volume != null && kind != null && id != null && instant != null && added != null && instant >= 0 && added >= 0) {
        MediaKey.create(volume, kind, id).getOrNull()?.let { TimelinePosition(instant, added, it) }
    } else null
    val folderVolume = get<String>("folders.folder.volume")
    val folderPath = get<String>("folders.folder.path")
    val folder = if (folderVolume != null && folderPath != null) FolderId(folderVolume, folderPath) else null
    return FolderViewport(
        FolderTarget(key, ordinal, position, folder, get<String>("folders.volume")),
        offset,
        get<Boolean>("folders.header") ?: false,
    )
}

internal fun SavedStateHandle.writeFolderViewport(anchor: FolderViewport) {
    this["folders.key"] = anchor.target.stableKey
    this["folders.ordinal"] = anchor.target.fallbackOrdinal
    this["folders.offset"] = anchor.pixelOffset
    this["folders.header"] = anchor.dayHeader
    val position = anchor.target.mediaPosition
    this["folders.media.volume"] = position?.key?.volumeName
    this["folders.media.kind"] = position?.key?.kind?.name
    this["folders.media.id"] = position?.key?.mediaStoreId
    this["folders.media.instant"] = position?.timelineInstant
    this["folders.media.added"] = position?.dateAdded
    this["folders.folder.volume"] = anchor.target.folder?.volumeName
    this["folders.folder.path"] = anchor.target.folder?.relativePath
    this["folders.volume"] = anchor.target.volumeName
}
