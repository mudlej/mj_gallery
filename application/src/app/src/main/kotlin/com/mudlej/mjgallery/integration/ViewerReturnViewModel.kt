package com.mudlej.mjgallery.integration

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionSurface
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.ViewerReturnOutcome
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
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
            TimelinePosition(result.item.timelineInstant, result.item.dateAdded, result.item.key))
        saved[KEY] = arrayListOf(request.id, request.collection.surface.name,
            request.collection.directory?.volumeName.orEmpty(), request.collection.directory?.relativePath.orEmpty(),
            request.collection.direction.name, request.position.timelineInstant.toString(),
            request.position.dateAdded.toString())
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
        val fields = saved.get<ArrayList<String>>(KEY)?.takeIf { it.size == 7 } ?: return null
        val surface = MediaCollectionSurface.entries.firstOrNull { it.name == fields[1] } ?: return null
        val direction = TimelineDirection.entries.firstOrNull { it.name == fields[4] } ?: return null
        val key = saved.get<ByteArray>(MEDIA_KEY)?.let { MediaKeyCodec().decode(it).getOrNull() } ?: return null
        val instant = fields[5].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val added = fields[6].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val directory = if (surface == MediaCollectionSurface.TIMELINE) null else AlbumId(fields[2], fields[3])
        return ViewerReturnState(ViewerReturnRequest(fields[0], MediaCollection(surface, directory, direction),
            TimelinePosition(instant, added, key)), ViewerReturnOutcome.RESOLVING)
    }

    private companion object {
        const val KEY = "viewer.return.request"
        const val MEDIA_KEY = "viewer.return.key"
    }
}
