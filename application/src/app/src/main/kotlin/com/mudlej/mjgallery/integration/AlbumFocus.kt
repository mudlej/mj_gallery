package com.mudlej.mjgallery.integration

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.TimelinePosition
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class AlbumFocusRequest(val album: AlbumId, val position: TimelinePosition)

@HiltViewModel
internal class AlbumFocusViewModel @Inject constructor(
    private val saved: SavedStateHandle,
) : ViewModel() {
    private val mutablePending = MutableStateFlow(
        saved.get<ArrayList<String>>(KEY)?.let(::decodeAlbumOpen)?.let { AlbumFocusRequest(it.album, it.position) },
    )
    val pending: StateFlow<AlbumFocusRequest?> = mutablePending.asStateFlow()

    fun request(album: AlbumId, position: TimelinePosition) {
        saved[KEY] = encodeAlbumOpen(album, position)
        mutablePending.value = AlbumFocusRequest(album, position)
    }

    fun placed() {
        saved.remove<ArrayList<String>>(KEY)
        mutablePending.value = null
    }

    private companion object {
        const val KEY = "album.focus.request"
    }
}
