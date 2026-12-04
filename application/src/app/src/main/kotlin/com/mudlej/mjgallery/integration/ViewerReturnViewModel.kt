package com.mudlej.mjgallery.integration

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaCollectionSurface
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TrashPosition
import com.mudlej.mjgallery.domain.media.TrashSortField
import com.mudlej.mjgallery.domain.media.savedFields
import com.mudlej.mjgallery.domain.media.trashPositionFromSaved
import com.mudlej.mjgallery.domain.media.ViewerReturnOutcome
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.domain.media.position
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class ViewerReturnState(val request: ViewerReturnRequest, val outcome: ViewerReturnOutcome) {
    val pending get() = request.takeIf { outcome == ViewerReturnOutcome.RESOLVING }
}

internal class ViewerReturnViewModel(private val saved: SavedStateHandle) : ViewModel() {
    private val mutableState = MutableStateFlow(restore())
    val state = mutableState.asStateFlow()

    fun delivered(result: MediaViewingRequest) {
        val request = ViewerReturnRequest(UUID.randomUUID().toString(), result.collection,
            result.item.position(result.collection.field), result.item.trashPosition)
        val identity = request.collection.membership.identityFields()
        saved[KEY] = arrayListOf(RETURN_DESCRIPTOR_VERSION, request.id, request.collection.surface.name,
            identity.first, identity.second,
            request.collection.direction.name, request.position.timelineInstant.toString(),
            request.position.dateAdded.toString(), request.collection.field.name, request.position.size.toString(),
            request.position.nameSortKey)
        val trash = result.collection.membership as? MediaCollectionMembership.Trash
        saved["viewer.return.trash.query"] = trash?.query
        saved["viewer.return.trash.order"] = trash?.order?.name
        saved["viewer.return.trash.position"] = result.item.trashPosition?.savedFields()
        saved["viewer.return.search.query"] = (result.collection.membership as? MediaCollectionMembership.Search)?.query
        saved[MEDIA_KEY] = MediaKeyCodec().encode(request.position.key)
        mutableState.value = ViewerReturnState(request, ViewerReturnOutcome.RESOLVING)
    }

    fun acknowledge(receipt: ViewerReturnReceipt): Boolean {
        val current = state.value ?: return false
        if (current.pending == null || current.request.id != receipt.requestId) return false
        saved.remove<ArrayList<String>>(KEY)
        saved.remove<ByteArray>(MEDIA_KEY)
        mutableState.value = current.copy(outcome = receipt.outcome)
        return true
    }

    fun cancel() {
        state.value?.pending?.let { acknowledge(ViewerReturnReceipt(it.id, ViewerReturnOutcome.CANCELLED)) }
    }

    private fun restore(): ViewerReturnState? {
        val stored = saved.get<ArrayList<String>>(KEY) ?: return null
        val fields = when {
            stored.size == 11 && stored[0] in setOf("4", RETURN_DESCRIPTOR_VERSION) -> stored.drop(1)
            stored.size == 8 && stored[0] in setOf("2", "3") -> stored.drop(1)
            stored.size == 7 -> stored
            else -> return null
        }
        val surface = MediaCollectionSurface.entries.firstOrNull { it.name == fields[1] } ?: return null
        if (surface == MediaCollectionSurface.TRASH && stored.size != 11 && (stored.size != 8 || stored[0] != "3")) return null
        if (surface == MediaCollectionSurface.SEARCH && stored[0] != RETURN_DESCRIPTOR_VERSION) return null
        val field = if (fields.size < 10) MediaSortField.DATE_TAKEN
            else MediaSortField.entries.firstOrNull { it.name == fields[7] } ?: return null
        val size = if (fields.size < 10) 0L else fields[8].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val nameKey = if (fields.size < 10) "" else fields[9]
        val direction = TimelineDirection.entries.firstOrNull { it.name == fields[4] } ?: return null
        val key = saved.get<ByteArray>(MEDIA_KEY)?.let { MediaKeyCodec().decode(it).getOrNull() } ?: return null
        val instant = fields[5].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val added = fields[6].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val trash = surface == MediaCollectionSurface.TRASH
        val membership = when {
            trash -> MediaCollectionMembership.Trash(saved.get<String>("viewer.return.trash.query").orEmpty(),
                saved.get<String>("viewer.return.trash.order")?.let { value -> TrashSortField.entries.firstOrNull { it.name == value } }
                    ?: return null)
            surface == MediaCollectionSurface.SEARCH -> if (fields[2].isEmpty() && fields[3].isEmpty())
                MediaCollectionMembership.Search(saved.get<String>("viewer.return.search.query") ?: return null) else return null
            else -> decodeMembership(surface, fields[2], fields[3]) ?: return null
        }
        val trashPosition = if (trash) trashPositionFromSaved(saved.get<ArrayList<String>>("viewer.return.trash.position"), key)
            ?: TrashPosition(null, key) else null
        return ViewerReturnState(ViewerReturnRequest(fields[0], MediaCollection(membership, direction, field),
            TimelinePosition(instant, added, key, size, nameKey), trashPosition), ViewerReturnOutcome.RESOLVING)
    }

    private companion object {
        const val KEY = "viewer.return.request"
        const val MEDIA_KEY = "viewer.return.key"
        const val RETURN_DESCRIPTOR_VERSION = "5"
    }
}

private fun MediaCollectionMembership.identityFields(): Pair<String, String> = when (this) {
    is MediaCollectionMembership.Trash, is MediaCollectionMembership.Search -> "" to ""
    MediaCollectionMembership.Timeline, MediaCollectionMembership.Locked -> "" to ""
    is MediaCollectionMembership.Hidden -> album?.volumeName.orEmpty() to album?.relativePath.orEmpty()
    is MediaCollectionMembership.Album -> album.volumeName to album.relativePath
    is MediaCollectionMembership.Folder -> folder.volumeName to folder.relativePath
}

private fun decodeMembership(
    surface: MediaCollectionSurface,
    volume: String,
    path: String,
): MediaCollectionMembership? = when (surface) {
    MediaCollectionSurface.TRASH, MediaCollectionSurface.SEARCH -> null
    MediaCollectionSurface.LOCKED -> MediaCollectionMembership.Locked.takeIf { volume.isEmpty() && path.isEmpty() }
    MediaCollectionSurface.HIDDEN -> if (volume.isEmpty() && path.isEmpty()) MediaCollectionMembership.Hidden()
        else volume.takeIf(String::isNotBlank)?.let { MediaCollectionMembership.Hidden(AlbumId(it, path)) }
    MediaCollectionSurface.TIMELINE -> if (volume.isEmpty() && path.isEmpty()) {
        MediaCollectionMembership.Timeline
    } else null
    MediaCollectionSurface.ALBUM -> volume.takeIf(String::isNotBlank)?.let {
        MediaCollectionMembership.Album(AlbumId(it, path))
    }
    MediaCollectionSurface.FOLDER -> volume.takeIf(String::isNotBlank)?.let {
        MediaCollectionMembership.Folder(FolderId(it, path))
    }
}
