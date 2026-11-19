package com.mudlej.mjgallery.feature.browse

import android.database.sqlite.SQLiteException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.ViewerReturnOutcome
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.library.HiddenAlbum
import com.mudlej.mjgallery.library.HiddenContent
import com.mudlej.mjgallery.library.HiddenMedia
import com.mudlej.mjgallery.library.HiddenMediaItem
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface HiddenState {
    data object Loading : HiddenState
    data object Failed : HiddenState
    data class Ready(
        val albums: List<HiddenAlbum>,
        val items: List<HiddenMediaItem>,
        val nameCollisions: List<AlbumId> = emptyList(),
    ) : HiddenState {
        val empty get() = albums.isEmpty() && items.isEmpty()
    }
}

internal sealed interface HiddenAlbumState {
    data object Loading : HiddenAlbumState
    data object Failed : HiddenAlbumState
    data class Ready(val items: List<MediaTile>, val unhideCount: Int) : HiddenAlbumState
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HiddenViewModel internal constructor(
    private val hidden: HiddenMedia,
    private val background: CoroutineDispatcher,
) : ViewModel() {
    @Inject constructor(hidden: HiddenMedia) : this(hidden, Dispatchers.Default)

    private val mutableState = MutableStateFlow<HiddenState>(HiddenState.Loading)
    internal val state: StateFlow<HiddenState> = mutableState.asStateFlow()
    private val mutableReceipt = MutableStateFlow<ViewerReturnReceipt?>(null)
    val receipt: StateFlow<ViewerReturnReceipt?> = mutableReceipt.asStateFlow()
    private val openAlbum = MutableStateFlow<AlbumId?>(null)
    internal val album: StateFlow<AlbumId?> = openAlbum.asStateFlow()
    private val albumAttempt = MutableStateFlow(0)
    internal val albumState: StateFlow<HiddenAlbumState> = combine(openAlbum, albumAttempt) { album, _ -> album }
        .flatMapLatest { album ->
            if (album == null) flowOf(HiddenAlbumState.Loading)
            else hidden.observeAlbum(album).map { result ->
                when (result) {
                    is Either.Left -> HiddenAlbumState.Failed
                    is Either.Right -> HiddenAlbumState.Ready(result.value.items, result.value.unhideCount)
                }
            }.distinctUntilChanged().flowOn(background).onStart { emit(HiddenAlbumState.Loading) }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, HiddenAlbumState.Loading)

    private val failures = Channel<Unit>(Channel.CONFLATED)
    internal val unhideFailed: Flow<Unit> = failures.receiveAsFlow()
    private val mutableWorking = MutableStateFlow(false)
    internal val working: StateFlow<Boolean> = mutableWorking.asStateFlow()
    private var observing: Job? = null

    init { observe() }

    internal fun retry() {
        mutableState.value = HiddenState.Loading
        observe()
    }

    internal fun retryAlbum() {
        albumAttempt.value++
    }

    internal fun openAlbum(album: AlbumId) {
        openAlbum.value = album
    }

    internal fun closeAlbum(): Boolean {
        if (openAlbum.value == null) return false
        openAlbum.value = null
        return true
    }

    private fun observe() {
        observing?.cancel()
        observing = viewModelScope.launch {
            try { hidden.prune() } catch (_: SQLiteException) {}
            hidden.observe().map { result ->
                when (result) {
                    is Either.Left -> HiddenState.Failed
                    is Either.Right -> result.value.ready()
                }
            }.distinctUntilChanged().flowOn(background).collect { state ->
                val open = openAlbum.value
                if (state is HiddenState.Ready && open != null && state.albums.none { it.album == open }) openAlbum.value = null
                mutableState.value = state
            }
        }
    }

    private fun HiddenContent.ready() = HiddenState.Ready(albums, items,
        collidingAlbums((catalogAlbums + albums.map { it.album } + items.mapNotNull { it.album }).distinct()))

    fun unhide(items: List<MediaTile>, done: () -> Unit) {
        viewModelScope.launch {
            try {
                withContext(NonCancellable) { hidden.unhide(items.map { it.key }) }
            } catch (_: SQLiteException) {
                failures.trySend(Unit)
                return@launch
            }
            done()
        }
    }

    internal fun unhideAlbum(album: AlbumId) {
        viewModelScope.launch {
            mutableWorking.value = true
            try {
                withContext(NonCancellable) { hidden.unhideAlbum(album) }
            } catch (_: SQLiteException) {
                failures.trySend(Unit)
                return@launch
            } finally {
                mutableWorking.value = false
            }
            if (openAlbum.value == album) openAlbum.value = null
        }
    }

    internal fun placed(request: ViewerReturnRequest, exact: Boolean) {
        mutableReceipt.value = ViewerReturnReceipt(request.id,
            if (exact) ViewerReturnOutcome.PLACED else ViewerReturnOutcome.TERMINAL_FALLBACK)
    }
}
