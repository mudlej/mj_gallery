package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.library.AlbumDetails
import com.mudlej.mjgallery.library.AlbumDetailsReader
import com.mudlej.mjgallery.library.StorageVolumeLabels
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal sealed interface AlbumDetailsState {
    data object Idle : AlbumDetailsState
    sealed interface Shown : AlbumDetailsState {
        val album: AlbumId
        val title: String
    }
    data class Loading(override val album: AlbumId, override val title: String) : Shown
    data class Ready(override val album: AlbumId, override val title: String, val details: AlbumDetails, val storage: String?) : Shown
    data class Failed(override val album: AlbumId, override val title: String, val storage: String?) : Shown
}

@HiltViewModel
class AlbumDetailsViewModel @Inject constructor(
    private val reader: AlbumDetailsReader,
    private val volumes: StorageVolumeLabels,
) : ViewModel() {
    private val mutableState = MutableStateFlow<AlbumDetailsState>(AlbumDetailsState.Idle)
    internal val state = mutableState.asStateFlow()
    private var work: Job? = null

    fun show(album: AlbumId, title: String) {
        work?.cancel()
        val loading = AlbumDetailsState.Loading(album, title)
        mutableState.value = loading
        work = viewModelScope.launch {
            val storage = async { volumes.describe(album.volumeName) }
            val details = reader.details(album)
            val volume = storage.await()
            if (state.value !== loading) return@launch
            mutableState.value = details.fold(
                { AlbumDetailsState.Failed(album, title, volume) },
                { AlbumDetailsState.Ready(album, title, it, volume) },
            )
        }
    }

    fun dismiss() {
        work?.cancel()
        mutableState.value = AlbumDetailsState.Idle
    }
}
