package com.mudlej.mjgallery.feature.viewer

import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.ViewerReader
import com.mudlej.mjgallery.media.VideoSessionEngineFactory
import com.mudlej.mjgallery.media.AnimatedMediaEngineFactory
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ViewerPage(val media: MediaTile, val available: Boolean = true)
data class ViewerState(
    val request: MediaViewingRequest? = null,
    val pages: List<ViewerPage> = emptyList(),
    val firstOrdinal: Int = 0,
    val count: Int = 1,
    val failed: Boolean = false,
    val confirmed: Boolean = false,
)

@HiltViewModel
class ViewerViewModel @Inject constructor(
    private val saved: SavedStateHandle,
    private val reader: ViewerReader,
    videoFactory: VideoSessionEngineFactory,
    gifFactory: AnimatedMediaEngineFactory,
) : ViewModel() {
    private val mutableState = MutableStateFlow(ViewerState())
    val state = mutableState.asStateFlow()
    private val playback = ViewerPlaybackSession(videoFactory, gifFactory)
    val video get() = playback.video
    val gif get() = playback.animated
    private var observation: Job? = null
    private var unavailable = saved.get<Boolean>("viewer.unavailable") ?: false

    fun open(initial: MediaViewingRequest) {
        if (state.value.request != null) return
        val restored = saved.get<Bundle>("viewer.request")?.viewerRequest()
        val request = restored ?: initial
        mutableState.value = ViewerState(request, listOf(ViewerPage(request.item)))
        observe(request)
    }

    fun select(key: MediaKey) {
        val state = state.value
        if (state.request?.item?.key == key) return
        val page = state.pages.firstOrNull { it.media.key == key } ?: return
        if (!page.available) return
        unavailable = false
        saved["viewer.unavailable"] = false
        val request = checkNotNull(state.request).copy(item = page.media)
        mutableState.value = state.copy(request = request, confirmed = false)
        playback.select(null)
        observe(request)
    }

    fun retry() { state.value.request?.let(::observe) }

    private fun observe(request: MediaViewingRequest) {
        observation?.cancel()
        saved["viewer.request"] = request.toViewerBundle()
        observation = viewModelScope.launch {
            reader.observe(request.collection, TimelinePosition(request.item.timelineInstant,
                request.item.dateAdded, request.item.key)).collect { result ->
                if (state.value.request?.item?.key != request.item.key) return@collect
                when (result) {
                    is Either.Left -> {
                        playback.select(null)
                        mutableState.value = state.value.copy(failed = true,
                            pages = listOf(ViewerPage(request.item, false)), confirmed = false)
                    }
                    is Either.Right -> {
                        val window = result.value
                        if (window.current == null) unavailable = true
                        saved["viewer.unavailable"] = unavailable
                        val current = if (unavailable) request.item else checkNotNull(window.current)
                        val updated = request.copy(item = current)
                        val pages = window.before.map { ViewerPage(it) } +
                            ViewerPage(current, !unavailable) + window.after.map { ViewerPage(it) }
                        playback.select(current.takeUnless { unavailable })
                        mutableState.value = ViewerState(updated, pages,
                            window.ordinal - window.before.size, window.count + if (window.current == null) 1 else 0,
                            confirmed = true)
                        saved["viewer.request"] = updated.toViewerBundle()
                    }
                }
            }
        }
    }

    fun setForeground(active: Boolean) {
        playback.setForeground(active)
    }

    fun pausePlayback() {
        playback.pause()
    }

    override fun onCleared() { playback.close() }
}
