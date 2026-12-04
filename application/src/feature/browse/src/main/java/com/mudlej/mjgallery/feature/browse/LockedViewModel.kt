package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.ShareLock
import com.mudlej.mjgallery.domain.media.ViewerReturnOutcome
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.library.LockedMedia
import com.mudlej.mjgallery.library.TimelineReaderFailure
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

internal sealed interface LockedState {
    data object Loading : LockedState
    data object Failed : LockedState
    data class Ready(val lock: ShareLock?, val items: List<MediaTile>) : LockedState
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LockedViewModel internal constructor(
    locked: LockedMedia,
    background: CoroutineDispatcher,
) : ViewModel() {
    @Inject constructor(locked: LockedMedia) : this(locked, Dispatchers.Default)

    private val attempt = MutableStateFlow(0)
    internal val state: StateFlow<LockedState> = attempt.flatMapLatest {
        locked.observe().map { result ->
            when (result) {
                is Either.Left -> if (result.value == TimelineReaderFailure.NOT_READY) LockedState.Loading else LockedState.Failed
                is Either.Right -> LockedState.Ready(result.value.lock, result.value.items)
            }
        }.distinctUntilChanged().flowOn(background).onStart { emit(LockedState.Loading) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LockedState.Loading)

    private val mutableReceipt = MutableStateFlow<ViewerReturnReceipt?>(null)
    val receipt: StateFlow<ViewerReturnReceipt?> = mutableReceipt.asStateFlow()

    internal fun retry() {
        attempt.value++
    }

    internal fun placed(request: ViewerReturnRequest, exact: Boolean) {
        mutableReceipt.value = ViewerReturnReceipt(request.id,
            if (exact) ViewerReturnOutcome.PLACED else ViewerReturnOutcome.TERMINAL_FALLBACK)
    }
}
