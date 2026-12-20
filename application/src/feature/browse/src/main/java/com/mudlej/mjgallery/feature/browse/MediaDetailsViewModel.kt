package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mudlej.mjgallery.domain.media.MediaDetails
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.details
import com.mudlej.mjgallery.domain.media.tileDetails
import com.mudlej.mjgallery.library.MediaDetailsGateway
import com.mudlej.mjgallery.media.details.MediaMetadataProbe
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

internal sealed interface MediaDetailsState {
    data object Idle : MediaDetailsState
    sealed interface Shown : MediaDetailsState {
        val tile: MediaTile
        val details: MediaDetails
    }
    data class Loading(override val tile: MediaTile, override val details: MediaDetails) : Shown
    data class Ready(override val tile: MediaTile, override val details: MediaDetails) : Shown
    data class Failed(override val tile: MediaTile, override val details: MediaDetails) : Shown
}

@HiltViewModel
class MediaDetailsViewModel @Inject constructor(
    private val gateway: MediaDetailsGateway,
    private val probe: MediaMetadataProbe,
) : ViewModel() {
    private val mutableState = MutableStateFlow<MediaDetailsState>(MediaDetailsState.Idle)
    internal val state = mutableState.asStateFlow()
    private var work: Job? = null

    fun show(tile: MediaTile) = load(tile, tile.tileDetails())

    private fun load(tile: MediaTile, shown: MediaDetails) {
        work?.cancel()
        val loading = MediaDetailsState.Loading(tile, shown)
        mutableState.value = loading
        work = viewModelScope.launch {
            try {
                supervisorScope {
                    val probed = async { probe.probe(tile.key) }
                    val store = gateway.details(tile.key)
                    val metadata = probed.await()
                    if (state.value !== loading) return@supervisorScope
                    val details = tile.details(store.getOrNull(), metadata)
                    mutableState.value = if (store.isLeft()) MediaDetailsState.Failed(tile, details)
                        else MediaDetailsState.Ready(tile, details)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (state.value === loading) mutableState.value = MediaDetailsState.Failed(tile, shown)
            } catch (_: OutOfMemoryError) {
                if (state.value === loading) mutableState.value = MediaDetailsState.Failed(tile, shown)
            }
        }
    }

    fun locationAccessResult(granted: Boolean) {
        val shown = state.value as? MediaDetailsState.Shown ?: return
        if (granted) load(shown.tile, shown.details.copy(location = null))
    }

    fun dismiss() {
        work?.cancel()
        mutableState.value = MediaDetailsState.Idle
    }
}
