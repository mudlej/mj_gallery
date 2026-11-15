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

internal fun FolderPageItem.target(): FolderTarget = when (val value = entry) {
    is FolderEntry.Volume -> FolderTarget.Volume(value.volumeName, globalOrdinal)
    is FolderEntry.Directory -> FolderTarget.Directory(value.id, globalOrdinal)
    is FolderEntry.Media -> FolderTarget.Media(value.item.position, globalOrdinal)
}

internal fun SavedStateHandle.folderViewport(): FolderViewport? {
    val key = savedValue<String>("folders.key") ?: return null
    val ordinal = savedValue<Int>("folders.ordinal")?.takeIf { it >= 0 } ?: return null
    val offset = savedValue<Int>("folders.offset") ?: return null
    val header = savedValue<Boolean>("folders.header") ?: if (get<Any?>("folders.header") == null) false else return null
    val target = when {
        key.startsWith("volume:") -> {
            if (hasSavedValue(FOLDER_FIELDS + MEDIA_FIELDS)) return null
            val volume = key.removePrefix("volume:").takeIf { it.isNotBlank() } ?: return null
            val payload = get<Any?>("folders.volume")
            if (payload != null && payload != volume) return null
            FolderTarget.Volume(volume, ordinal)
        }
        key.startsWith("folder:") -> {
            if (hasSavedValue(MEDIA_FIELDS) || get<Any?>("folders.volume") != null) return null
            val folder = restoredFolderKey(key) ?: return null
            if (hasSavedValue(FOLDER_FIELDS) &&
                (savedValue<String>("folders.folder.volume") != folder.volumeName ||
                    savedValue<String>("folders.folder.path") != folder.relativePath)) return null
            FolderTarget.Directory(folder, ordinal)
        }
        key.startsWith("media:") -> {
            if (hasSavedValue(FOLDER_FIELDS) || get<Any?>("folders.volume") != null) return null
            val volume = savedValue<String>("folders.media.volume") ?: return null
            val kindName = savedValue<String>("folders.media.kind") ?: return null
            val kind = MediaKind.entries.firstOrNull { it.name == kindName } ?: return null
            val id = savedValue<Long>("folders.media.id") ?: return null
            val instant = savedValue<Long>("folders.media.instant")?.takeIf { it >= 0 } ?: return null
            val added = savedValue<Long>("folders.media.added")?.takeIf { it >= 0 } ?: return null
            val media = MediaKey.create(volume, kind, id).getOrNull() ?: return null
            val size = savedValue<Long>("folders.media.size")?.takeIf { it >= 0 } ?: 0L
            val name = savedValue<String>("folders.media.name").orEmpty()
            FolderTarget.Media(TimelinePosition(instant, added, media, size, name), ordinal).takeIf { it.stableKey == key } ?: return null
        }
        else -> return null
    }
    return FolderViewport(target, offset, header)
}

internal fun SavedStateHandle.writeFolderViewport(anchor: FolderViewport) {
    this["folders.key"] = anchor.target.stableKey
    this["folders.ordinal"] = anchor.target.fallbackOrdinal
    this["folders.offset"] = anchor.pixelOffset
    this["folders.header"] = anchor.dayHeader
    (FOLDER_FIELDS + MEDIA_FIELDS + "folders.volume").forEach { this[it] = null }
    when (val target = anchor.target) {
        is FolderTarget.Volume -> this["folders.volume"] = target.volumeName
        is FolderTarget.Directory -> {
            this["folders.folder.volume"] = target.folder.volumeName
            this["folders.folder.path"] = target.folder.relativePath
        }
        is FolderTarget.Media -> {
            this["folders.media.volume"] = target.position.key.volumeName
            this["folders.media.kind"] = target.position.key.kind.name
            this["folders.media.id"] = target.position.key.mediaStoreId
            this["folders.media.instant"] = target.position.timelineInstant
            this["folders.media.added"] = target.position.dateAdded
            this["folders.media.size"] = target.position.size
            this["folders.media.name"] = target.position.nameSortKey
        }
    }
}

internal fun SavedStateHandle.clearFolderViewport() {
    (FOLDER_FIELDS + MEDIA_FIELDS + listOf("folders.key", "folders.ordinal", "folders.offset", "folders.header", "folders.volume"))
        .forEach { remove<Any?>(it) }
}

private inline fun <reified T> SavedStateHandle.savedValue(key: String): T? = get<Any?>(key) as? T
private fun SavedStateHandle.hasSavedValue(keys: List<String>) = keys.any { get<Any?>(it) != null }

private val FOLDER_FIELDS = listOf("folders.folder.volume", "folders.folder.path")
private val MEDIA_FIELDS = listOf("folders.media.volume", "folders.media.kind", "folders.media.id",
    "folders.media.instant", "folders.media.added", "folders.media.size", "folders.media.name")

private fun restoredFolderKey(value: String): FolderId? {
    val lengthEnd = value.indexOf(':', 7).takeIf { it > 7 } ?: return null
    val volumeLength = value.substring(7, lengthEnd).toIntOrNull()?.takeIf { it > 0 } ?: return null
    val volumeStart = lengthEnd + 1
    if (volumeLength >= value.length - volumeStart) return null
    val volumeEnd = volumeStart + volumeLength
    if (value[volumeEnd] != ':') return null
    val volume = value.substring(volumeStart, volumeEnd).takeIf { it.isNotBlank() } ?: return null
    val pathLengthEnd = value.indexOf(':', volumeEnd + 1).takeIf { it > volumeEnd + 1 } ?: return null
    val pathLength = value.substring(volumeEnd + 1, pathLengthEnd).toIntOrNull()?.takeIf { it >= 0 } ?: return null
    val path = value.substring(pathLengthEnd + 1)
    if (path.length != pathLength) return null
    return FolderId(volume, path)
}
